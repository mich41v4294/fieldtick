package app.fieldtick.engine

import app.fieldtick.location.distanceTo
import app.fieldtick.alarms.AlarmEngine
import app.fieldtick.alarms.AlarmEventType
import app.fieldtick.alarms.AlarmInputs
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.alarms.AlarmState
import app.fieldtick.alarms.AlarmUpdate
import app.fieldtick.alarms.DeviceAlarmEvent
import app.fieldtick.alarms.DeviceAlarmKind
import app.fieldtick.alarms.DeviceAlarmLevels
import app.fieldtick.audio.AlertKind
import app.fieldtick.audio.AudioAlert
import app.fieldtick.audio.AudioReading
import app.fieldtick.audio.WatchCoverage
import app.fieldtick.audio.media.HeadsetGesture
import app.fieldtick.audio.speech.RockPrompt
import app.fieldtick.data.SessionStats
import app.fieldtick.data.db.EventKinds
import app.fieldtick.data.db.Find
import app.fieldtick.model.FindVisibility
import app.fieldtick.data.db.RockMeasurement
import app.fieldtick.data.db.SessionSpectrumRow
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.db.withVisibility
import app.fieldtick.data.doselog.DeviceDoseTracker
import app.fieldtick.data.doselog.DoseMath
import app.fieldtick.data.settings.DeviceBackground
import app.fieldtick.detector.AlertSource
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorStateException
import app.fieldtick.detector.DeviceAlarmSettings
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.InstalledDrivers
import app.fieldtick.detector.UnsupportedCapabilityException
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.CalibrationProvenance
import app.fieldtick.model.CalibrationSourceKind
import app.fieldtick.model.Clock
import app.fieldtick.model.GeoFix
import app.fieldtick.model.LinkState
import app.fieldtick.model.Sample
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.DeviceUpdate
import app.fieldtick.session.SessionState
import app.fieldtick.session.Target
import app.fieldtick.session.isSimulated
import app.fieldtick.signal.BackgroundSource
import app.fieldtick.signal.BackgroundState
import app.fieldtick.signal.HotspotEventType
import app.fieldtick.signal.RockAssessment
import app.fieldtick.signal.RockPhase
import app.fieldtick.signal.RockProtocol
import app.fieldtick.signal.RockProtocolSetup
import app.fieldtick.signal.RockResult
import app.fieldtick.signal.SignalConfig
import app.fieldtick.signal.SignalProcessor
import app.fieldtick.signal.SignalSnapshot
import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.IsotopeClassifier
import app.fieldtick.signal.spectrum.IsotopeHint
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.signal.spectrum.SpectrumData
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WatchAction
import app.fieldtick.wearbridge.WatchSettingsMessage
import java.time.LocalDateTime
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** [runCatching] that lets cancellation propagate (never swallow a CancellationException). */
internal suspend inline fun <T> runSafe(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: Throwable) {
    if (e is CancellationException) throw e
    Result.failure(e)
}

/** Engine behaviour that is not a user setting. */
data class EngineTuning(
    /** Before the first sample of a survey, the no-data age starts this much after the survey start (connect time). */
    val initialGraceMs: Long = 10_000,
    /** Alarm rules are evaluated at least this often (also without data, for the watchdog). */
    val alarmTickMs: Long = 1_000,
    val watchRelayMs: Long = 1_000,
    /** A find takes the peak of this window. */
    val findPeakWindowMs: Long = 10_000,
    /** GPS fixes older than this are not attached to a find. */
    val findFixMaxAgeMs: Long = 30_000,
    /** A rock measurement links to the latest find if that is at most this old … */
    val rockFindLinkMs: Long = 120_000,
    /** … and within this distance (or either has no position). */
    val rockFindLinkM: Double = 20.0,
    /** Spoken rock-measurement progress interval. */
    val rockProgressSpeakMs: Long = 20_000,
    /** The Data Layer counts as working if it delivered within this window. */
    val watchFreshMs: Long = 5_000,
    /**
     * Legacy persisted backgrounds (saved before σ and the capture length were stored) are assumed to come
     * from a capture this long.
     */
    val restoredBackgroundCaptureMs: Long = 60_000,
    /**
     * Simulated detectors only: how long the field is held at plain background before a background capture
     * starts (the simulated device's own filter needs a few seconds to settle). 0 = start immediately.
     */
    val simulatorQuietLeadMs: Long = 5_000,
    /**
     * A recording cut off (process death, reboot) at most this long ago, with the same detector, is continued
     * when recording starts again, instead of starting a new session.
     */
    val resumeSessionWithinMs: Long = 30 * 60_000L,
    /** Session-dose integration skips gaps longer than this. */
    val maxDoseGapMs: Long = 10_000,
    /** An audio problem must last this long before it counts (output start and TTS init take a moment). */
    val audioHealthGraceMs: Long = 8_000,
    /** An expected watch that received nothing for this long (or whose guard didn't arm) is a problem. */
    val watchLostMs: Long = 30_000,
)

/**
 * The survey orchestrator: one per process, driven by the foreground service.
 *
 * Data flow: [DeviceSession] samples → [SignalProcessor] (per detector serial) → [AlarmEngine] (also on a
 * 1 Hz tick without data) → outputs: [AudioPort] (ticks/speech), [AlarmNotifier] (notification),
 * [WatchPort] (alarm messages + 1 Hz [LiveFrame]s), [RecorderPort] (session recording) — and the UI via
 * [state].
 *
 * Threading: everything runs on one single-threaded [dispatcher] (the signal and alarm engines are not
 * thread-safe); commands may be called from any thread and are posted there.
 *
 * Earbud gestures: SINGLE = announce (handled inside the audio layer), DOUBLE = mark find,
 * TRIPLE = acknowledge alarms.
 */
class SurveyEngine(
    private val device: DeviceSession,
    private val store: SurveyStore,
    private val audio: AudioPort,
    private val watch: WatchPort,
    private val notifier: AlarmNotifier,
    private val location: LocationPort,
    private val phoneBattery: PhoneBatteryPort,
    private val clock: Clock,
    parentScope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    /** For CPU work off the engine thread (isotope classification). */
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val tuning: EngineTuning = EngineTuning(),
    /** User-visible texts (alarm notification / watch card, find notes …), in the app locale. */
    private val texts: EngineTexts = EnglishEngineTexts,
    /** Single non-blocking hook for external integrations (broadcasts, MQTT / HA). */
    private val integrations: IntegrationSink = NoIntegrationSink,
    /** The user's in-app energy calibration per detector (calibration wizard); the detector's own when it returns null. */
    private val spectrumCalibration: app.fieldtick.detector.calibration.SpectrumCalibrationSource =
        app.fieldtick.detector.calibration.SpectrumCalibrationSource.None,
) : EngineCommands {

    private val scope = CoroutineScope(
        parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]) + dispatcher +
            CoroutineExceptionHandler { _, e -> device.log("engine error: ${e.javaClass.simpleName}: ${e.message}") },
    )

    private val _state = MutableStateFlow(SurveyState())

    /** The UI-facing state. */
    val state: StateFlow<SurveyState> = _state.asStateFlow()

    // ---- engine-thread state ---------------------------------------------------------------------
    @Volatile private var running = false
    /** Incremented on every start/stop; async work captures it and drops its result if it changed. */
    @Volatile private var epoch = 0
    private val lifecycle = Mutex()
    /** Commands belong to one survey epoch; stopping cancels this scope and every job in it. */
    private val commandLock = Any()
    private val commandJobs = mutableSetOf<Job>()
    @Volatile private var commandScope = newCommandScope()
    private var target: Target? = null
    private var audioStarted = false
    private var settings = AppSettings()
    private var settingsLoaded = false
    private val alarms = AlarmEngine()
    private var processor: SignalProcessor? = null
    private var identity: DetectorIdentity? = null
    private var handshake: HandshakeResult? = null
    /** The connected detector reports no dose rate: µSv/h comes from cps / sensitivity. */
    private var doseRateDerived = false
    /** The last snapshot of *this* survey (null until its first sample). */
    private var currentSnap: SignalSnapshot? = null
    private var surveyStartElapsed = 0L
    private var lastDataElapsed = 0L
    private var lastAlarmUpdate = Long.MIN_VALUE
    private val pendingDeviceAlarms = mutableListOf<DeviceAlarmEvent>()
    private var sessionDose = 0.0
    private var prevDoseSample: Sample? = null
    /** Phone fixes of this survey, to position readings a detector replays after a link gap ([onBackfill]). */
    private val fixHistory = FixHistory()
    /** Backfill of the current link gap not yet summarised in the recording: count, first/last wall time, positioned. */
    private var backfillCount = 0
    private var backfillFromWall = 0L
    private var backfillToWall = 0L
    private var backfillPositioned = 0
    /** Picks the detector dose-counter readings written to the session (the personal dose log prefers them). */
    private var deviceDoseTracker = DeviceDoseTracker()
    private val history = HistoryBuffer()
    private val recent = ArrayDeque<SignalSnapshot>()
    private var recorder: RecorderPort? = null
    private var wantRecording = false
    private var recordingStarting = false
    private var recorderStatsJob: Job? = null
    /** The spectrum-along-the-walk loop of the current recording ([spectralLoop]). */
    private var spectralJob: Job? = null
    private val surveyJobs = mutableListOf<Job>()
    private var findsCount = 0
    private val peakSession = app.fieldtick.signal.peak.PeakSession()
    private var lastBackgroundCps = 0.0
    private var lastPeakFixWallMs = 0L
    private var lastFind: FindRecord? = null
    private var rockActive = false
    private var rockSaving = false
    private var rockBaseline: Spectrum? = null
    /** Identifies the current rock measurement (a late baseline read must not leak into the next one). */
    private var rockToken = 0
    private var rockLastSpokenMs = 0L
    /** Standard-protocol setup of the running/saving rock measurement (null = quick measurement). */
    private var rockProtocol: RockProtocolSetup? = null
    /** Explicit find to link when the measurement was started from that find's detail screen. */
    private var rockTargetFindId: Long? = null
    /** Capture time of the background frozen at the start of a standard measurement (null = automatic/unknown). */
    private var rockBackgroundCapturedAt: Long? = null
    /** The command that is holding a simulated detector quiet before a background capture starts. */
    private var backgroundLeadJob: Job? = null
    @Volatile private var backgroundSettling = false
    /** Armed by the open wizard: the watch's rock button then starts a standard measurement. */
    private var armedRockProtocol: RockProtocolSetup? = null
    private var armedRockFindId: Long? = null
    private var backgroundSpectrum: Pair<String, SpectrumSnapshot?>? = null
    /** Bumped by [invalidateBackgroundSpectrum]; a lookup that raced an invalidation doesn't cache its result. */
    private var backgroundSpectrumGen = 0
    private var alarmRegisters: DeviceAlarmState? = null
    /** The detector's own latest GPS fix this survey (DEVICE_POSITION), stamped on receipt. */
    @Volatile private var detectorFix: GeoFix? = null
    /** A power-off was sent (or is being sent): the link's end is expected, no connection-lost alarm. */
    @Volatile private var expectedShutdown = false
    private var phoneBatteryNow: PhoneBattery? = null
    // ---- output health (see checkHealth) ----
    /** Result of this survey's openWatchApp() (null = still trying). */
    private var watchOpenResult: Boolean? = null
    /** Since when the audio path has had its current problem (0 = healthy). */
    private var audioBadSince = 0L
    private var audioBadKind: AudioProblem? = null
    /** The watch was told about this audio episode ("Audio off"). */
    private var audioNoticeSent = false
    /**
     * TTS failed at least once since it was last ready. The announcer's `failed` flag drops back to false while it
     * re-binds the engine (then fails again), so it alone flaps; this holds until speech is actually ready.
     */
    private var speechFailedSinceReady = false
    /** The watch problem last announced in the earbuds (null = none / restored). */
    private var announcedWatchProblem: WatchProblem? = null
    private val updates = Channel<DeviceUpdate>(Channel.UNLIMITED)

    /** One ordered output queue: an old alarm is always sent before the final DISCONNECTED frame. */
    private sealed interface WatchOutput {
        data class Live(
            val frame: LiveFrame,
            val completion: CompletableDeferred<Boolean>? = null,
            val allowStale: Boolean = false,
        ) : WatchOutput
        data class Alarm(val message: AlarmMessage) : WatchOutput
        data class Settings(val message: WatchSettingsMessage) : WatchOutput
        data class Pinpoint(val message: app.fieldtick.wearbridge.PinpointMessage) : WatchOutput
    }
    private val watchOutput = Channel<WatchOutput>(Channel.UNLIMITED)

    private data class FindRecord(val id: Long, val elapsedMs: Long, val fix: GeoFix?)

    /**
     * Latest audio facts. Declared before the `init` block on purpose: the pipelines started there may run their first
     * item immediately (an immediate dispatcher, or the first settings emission), and [publishAudio] reads this. A
     * declaration after `init` is still null at that moment ("AudioStatus.getMuted" NPE at app start).
     */
    private var lastAudioStatus = AudioStatus()

    init {
        device.sink = { updates.trySend(it) }
        watch.onAction = { a -> onWatchAction(a) }
        audio.onHeadsetGesture = { g ->
            when (g) {
                HeadsetGesture.SINGLE -> Unit // the audio layer announces itself
                HeadsetGesture.DOUBLE -> post { markFindInternal(texts.findNoteFromEarbuds()) }
                HeadsetGesture.TRIPLE -> acknowledgeAlarms()
            }
        }
        // The pipelines below must survive any single failure: a dead consumer would mean silent alarms.
        scope.launch { for (u in updates) guarded("device update") { handleDeviceUpdate(u) } }
        scope.launch { store.settings.collect { s -> guarded("settings") { applySettings(s) } } }
        scope.launch {
            for (m in watchOutput) guarded("watch output") { deliverWatchOutput(m) }
        }
        scope.launch { device.state.collect { guarded("session state") { onSessionState(it) } } }
        scope.launch { device.log.collect { lines -> _state.update { it.copy(log = lines) } } }
        scope.launch { audio.status.collect { guarded("audio status") { onAudioStatus(it) } } }
        scope.launch { watch.status.collect { w -> _state.update { it.copy(watch = w) } } }
        scope.launch {
            combine(location.status, location.lastFix) { s, f -> s.copy(lastFix = f) }.collect { g ->
                _state.update {
                    it.copy(gps = g.copy(backgroundCapable = it.gps.backgroundCapable, fromDetector = it.gps.fromDetector, detectorFix = it.gps.detectorFix))
                }
            }
        }
        scope.launch { phoneBattery.battery.collect { phoneBatteryNow = it } }
        // Background spectra change outside the engine too (spectrum list, find detail, restore).
        scope.launch {
            try {
                store.backgroundSpectraChanges.collect { invalidateBackgroundSpectrumInternal() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                log("background spectrum observer failed: ${e.message}")
            }
        }
    }

    private fun log(msg: String) = device.log(msg)

    /** Runs [block], logging (not propagating) failures; cancellation still propagates. */
    private suspend inline fun guarded(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log("$what failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun newCommandScope(): CoroutineScope = CoroutineScope(
        scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) + dispatcher +
            CoroutineExceptionHandler { _, e -> device.log("engine command error: ${e.javaClass.simpleName}: ${e.message}") },
    )

    /** Lifecycle work is not cancelled by a survey stop: stop itself must be able to finish. */
    private fun postLifecycle(block: suspend () -> Unit): Job = scope.launch { block() }

    private fun commandCurrent(myEpoch: Int, owner: CoroutineScope, requireRunning: Boolean): Boolean =
        owner.isActive && commandScope === owner && epoch == myEpoch && (!requireRunning || running)

    /**
     * Posts a command to the current survey's scope. The scope and epoch are captured while holding
     * [commandLock], so a stop cannot miss a job between capturing them and tracking it.
     */
    private fun post(block: suspend () -> Unit): Job = post(block, requireRunning = true)

    private fun post(block: suspend () -> Unit, requireRunning: Boolean): Job = synchronized(commandLock) {
        val owner = commandScope
        val myEpoch = epoch
        val job = owner.launch {
            val self = coroutineContext[Job]
            try {
                if (commandCurrent(myEpoch, owner, requireRunning)) block()
            } finally {
                synchronized(commandLock) { commandJobs.remove(self) }
            }
        }
        commandJobs += job
        job
    }

    /** Runs [block] on the engine thread in the current survey's command scope. */
    private suspend fun <T> onEngine(block: suspend () -> T): T = onEngine(block, requireRunning = true)

    private suspend fun <T> onEngine(block: suspend () -> T, requireRunning: Boolean): T {
        val deferred = synchronized(commandLock) {
            val owner = commandScope
            val myEpoch = epoch
            val created = owner.async {
                val self = coroutineContext[Job]
                try {
                    if (!commandCurrent(myEpoch, owner, requireRunning)) {
                        throw CancellationException("survey command is stale")
                    }
                    block()
                } finally {
                    synchronized(commandLock) { commandJobs.remove(self) }
                }
            }
            commandJobs += created
            created
        }
        return deferred.await()
    }

    /** Cancels all commands of the old epoch and installs a fresh scope for the next one. */
    private fun cancelCommands() {
        synchronized(commandLock) {
            val old = commandScope
            commandScope = newCommandScope()
            old.cancel()
            commandJobs.forEach { it.cancel() }
            commandJobs.clear()
        }
    }

    // =============================================================================================
    // Lifecycle (called by the foreground service)
    // =============================================================================================

    /**
     * Starts a survey with [target]. [userVisible]: the start came from a visible activity or a user tap,
     * so audio may start (Android 17 restricts starting audio from the background). Otherwise audio waits for
     * [enableAudio] and [SurveyState.audio] shows `backgroundAudioBlocked`.
     */
    fun startSurvey(target: Target, userVisible: Boolean): Job = postLifecycle { lifecycle.withLock { startLocked(target, userVisible) } }

    private suspend fun startLocked(target: Target, userVisible: Boolean) {
        // A start for the running target is a duplicate of this survey — unless a power-off is expected
        // (or finishing): then it is a real reconnect request and must restart from scratch. The early
        // return below would otherwise swallow it (or restart only the session): the armed shutdown stays
        // armed, the power-off notice stays set, and the dying session's queued DeviceUpdate.PoweredOff —
        // which the full path below drops — would then stop the "reconnected" survey.
        if (running && this.target == target && !expectedShutdown) {
            if (userVisible) enableAudioInternal()
            if (!device.isActive) device.start(target)
            return
        }
        if (running) {
            val final = stopLocked()
            // A target switch is a session boundary too: put the old survey's final frame on the same
            // ordered watch queue before any frame of the new survey.
            if (final != null) sendFinalFrame(final, epoch)
        }
        if (!settingsLoaded) settings = withTimeoutOrNull(3_000) { store.settings.first() } ?: settings
        epoch++
        cancelCommands()
        running = true
        this.target = target
        identity = null
        handshake = null
        processor = null
        doseRateDerived = false
        currentSnap = null
        surveyStartElapsed = clock.elapsedMs()
        lastDataElapsed = 0
        lastAlarmUpdate = Long.MIN_VALUE
        sessionDose = 0.0
        prevDoseSample = null
        fixHistory.clear()
        backfillCount = 0
        deviceDoseTracker = DeviceDoseTracker()
        pendingDeviceAlarms.clear()
        history.clear()
        recent.clear()
        peakSession.clear()
        lastBackgroundCps = 0.0
        lastPeakFixWallMs = 0L
        findsCount = 0
        lastFind = null
        rockActive = false
        rockSaving = false
        rockBaseline = null
        rockProtocol = null
        rockBackgroundCapturedAt = null
        rockToken++
        rockTargetFindId = null
        armedRockProtocol = null
        armedRockFindId = null
        backgroundSpectrum = null
        backgroundSpectrumGen++
        recordingStarting = false
        alarmRegisters = null
        detectorFix = null
        expectedShutdown = false
        watchOpenResult = null
        audioBadSince = 0L
        audioBadKind = null
        speechFailedSinceReady = false
        audioNoticeSent = false
        announcedWatchProblem = null
        alarms.reset()
        alarms.config = settings.alarm
        wantRecording = settings.map.recordTrack
        _state.update {
            it.copy(
                phase = SurveyPhase.RUNNING, target = target,
                link = LinkInfo(bluetoothOn = it.link.bluetoothOn), device = null, reading = null,
                background = BackgroundInfo(), alarms = AlarmInfo(), sessionDoseMicroSv = 0.0,
                recording = RecordingInfo(), rock = RockInfo(), spectrum = SpectrumInfo(), finds = FindsInfo(), history = emptyList(),
                peak = peakInfoFor(settings.alarm),
                health = HealthInfo(), detectorPoweredOff = false, gps = it.gps.copy(fromDetector = false, detectorFix = null),
            )
        }
        log("survey started (${describe(target)}${if (userVisible) "" else ", background start"})")
        // Updates still queued from a previous run belong to it (possibly another detector).
        while (updates.tryReceive().isSuccess) { /* drop */ }
        device.start(target)
        if (userVisible) enableAudioInternal() else publishAudio()
        surveyJobs += scope.launch { tickLoop() }
        surveyJobs += scope.launch { relayLoop() }
        surveyJobs += scope.launch {
            guarded("open watch app") {
                val ok = watch.openWatchApp()
                watchOpenResult = ok
                if (!ok) log("watch guard not confirmed running")
            }
        }
        surveyJobs += scope.launch { guarded("watch settings") { sendWatchSettings() } }
        surveyJobs += scope.launch {
            try {
                // LocationPort.lastFix carries the latest; the history positions replayed detector data.
                location.fixes().collect { fixHistory.add(it) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                log("location failed: ${e.message}")
            }
        }
    }

    /**
     * Ends the survey: disconnects, finishes the recording, silences outputs, then disarms the watch with a
     * final DISCONNECTED frame (retried; skipped if a new survey started meanwhile). The job completes when
     * all of that is done — the foreground service keeps the process up until then.
     */
    fun stopSurvey(): Job = postLifecycle {
        val final = lifecycle.withLock { stopLocked() } ?: return@postLifecycle
        val myEpoch = epoch
        // Not cancellable: the watch must learn that the session ended, or its guard keeps alarming. Retried,
        // but abandoned as soon as a new survey starts (its frames must be the last word).
        withContext(NonCancellable) {
            for (attempt in 1..FINAL_FRAME_ATTEMPTS) {
                if (running || epoch != myEpoch) break
                if (sendFinalFrame(final, myEpoch)) break
                if (attempt < FINAL_FRAME_ATTEMPTS) delay(FINAL_FRAME_RETRY_MS)
            }
        }
    }

    /** Allows audio for a survey that was started in the background. Call only from a user-visible context. */
    fun enableAudio(): Job = post { enableAudioInternal() }

    /** The foreground service holds (or lost) the `location` FGS type. */
    fun setLocationBackgroundCapable(capable: Boolean) = post({
        _state.update { it.copy(gps = it.gps.copy(backgroundCapable = capable)) }
    }, requireRunning = false)

    /** Bluetooth adapter switched on/off. */
    fun onBluetoothStateChanged(on: Boolean) = device.onBluetoothStateChanged(on)

    /** The detector came into range (CompanionDeviceManager presence) — skip the reconnect backoff. */
    fun onDetectorNearby() = device.kick()

    val isRunning: Boolean get() = _state.value.isRunning

    /**
     * Stops the running survey; returns the final watch frame to send (null if nothing was running).
     * Every reset happens before the first suspension, so a survey started right after can't be clobbered.
     */
    private suspend fun stopLocked(): LiveFrame? {
        if (!running) return null
        val stoppingEpoch = epoch
        running = false
        epoch++
        cancelCommands()
        surveyJobs.forEach { it.cancel() }
        surveyJobs.clear()
        device.stop()
        processor?.cancelRockMeasurement()
        processor?.cancelBackgroundCapture()
        backgroundLeadJob = null
        backgroundSettling = false
        device.setSimulatorQuiet(false)
        processor = null
        currentSnap = null
        identity = null
        handshake = null
        rockActive = false
        rockBaseline = null
        val r = recorder
        recorder = null
        recorderStatsJob?.cancel()
        spectralJob?.cancel()
        wantRecording = false
        if (audioStarted) runCatching { audio.stop() }
        audioStarted = false
        alarms.reset()
        pendingDeviceAlarms.clear()
        notifier.cancel()
        val final = buildFrame(_state.value).copy(
            link = LinkState.DISCONNECTED, alarm = AlarmLevel.NONE, recording = false, rockProgress = -1f,
            surveyEpoch = stoppingEpoch.toLong(),
        )
        _state.update {
            it.copy(
                phase = SurveyPhase.IDLE, alarms = AlarmInfo(), rock = RockInfo(), recording = RecordingInfo(), health = HealthInfo(),
                // A stopped simulated detector is off: the session owns the simulator instance, so stopping
                // the session (manually or through a power-off) drops it — nothing is "still on" to reconnect
                // to, and the notice with its Connect action is the way back in. A real detector keeps
                // running after the app disconnects: only the power-off flow (expectedShutdown) judges it off.
                detectorPoweredOff = it.detectorPoweredOff || expectedShutdown || target?.isSimulated == true,
                link = it.link.copy(state = LinkState.DISCONNECTED, dataAgeMs = null, readingStale = false),
            )
        }
        publishAudio()
        log("survey stopped")
        if (r != null) {
            val chosen = chosenFix(clock.elapsedMs())
            integrations.onSessionEvent(_state.value, "stopped", r.sessionId, r.startWallMs, clock.nowMs(), chosen?.fix, chosen?.fromDetector == true)
            deviceDoseTracker.last()?.let { (v, wall) -> r.event(DoseMath.DEVICE_DOSE_EVENT, AlarmLevel.NONE, DoseMath.counterPayload(v), wall) }
            r.event(EventKinds.DISCONNECTED, payload = "{\"reason\":\"survey stopped\"}", wallMs = clock.nowMs())
            withContext(NonCancellable) {
                try {
                    // Bounded: a wedged database must not hold the lifecycle lock (and block the next Start).
                    if (withTimeoutOrNull(RECORDER_FINISH_TIMEOUT_MS) { r.finish() } == null) {
                        log("recording finish timed out; the session is closed on the next app start")
                    }
                } catch (e: Exception) {
                    log("recording finish failed: ${e.message}")
                }
            }
        }
        return final
    }

    private fun enableAudioInternal() {
        if (!running) return
        if (audioStarted) {
            // Started, but its output died (the render loop gave up): a user-visible moment may restart it.
            if (_state.value.health.audio != AudioProblem.OUTPUT_DEAD) return
            log("audio output not running: restarting it")
            try {
                audio.stop()
            } catch (e: Exception) {
                log("audio stop failed: ${e.message}")
            }
            audioStarted = false
        }
        audioStarted = true
        try {
            audio.start()
        } catch (e: Exception) {
            audioStarted = false
            log("audio start failed: ${e.message}")
        }
        publishAudio()
    }

    // =============================================================================================
    // Device updates
    // =============================================================================================

    private suspend fun handleDeviceUpdate(u: DeviceUpdate) {
        if (!running) return
        val updateEpoch = epoch
        when (u) {
            is DeviceUpdate.Connected -> onConnected(u.handshake, u.reconnect, updateEpoch)
            is DeviceUpdate.Samples -> {
                if (epoch != updateEpoch) return
                doseRateDerived = u.doseRateDerived
                summariseBackfill()
                onSamples(u.samples, updateEpoch)
            }
            is DeviceUpdate.Backfill -> if (epoch == updateEpoch) onBackfill(u.samples)
            is DeviceUpdate.DeviceEvents -> onDeviceEvents(u)
            is DeviceUpdate.LinkLost -> {
                summariseBackfill()
                recorder?.event(EventKinds.DISCONNECTED, payload = jsonString("reason", u.reason ?: ""), wallMs = clock.nowMs())
            }
            is DeviceUpdate.PoweredOff -> {
                log("detector turned off from the app: ending the survey")
                recorder?.event(EventKinds.DISCONNECTED, payload = jsonString("reason", "detector turned off from the app"), wallMs = clock.nowMs())
                _state.update { it.copy(detectorPoweredOff = true) }
                // The normal stop path: final DISCONNECTED frame to the watch (disarms its guard), recording closed.
                stopSurvey()
            }
            is DeviceUpdate.DevicePosition -> {
                detectorFix = u.fix
                publishPositionSource(clock.elapsedMs())
            }
        }
    }

    /** The fix for track points and finds right now (phone or detector GPS, see [PositionChoice]). */
    private fun chosenFix(now: Long): PositionChoice.Chosen? =
        PositionChoice.choose(location.lastFix.value, detectorFix, now, tuning.findFixMaxAgeMs)

    private fun publishPositionSource(now: Long) {
        val c = chosenFix(now)
        val fromDetector = c?.fromDetector == true
        if (_state.value.gps.fromDetector != fromDetector || _state.value.gps.detectorFix !== detectorFix) {
            _state.update { it.copy(gps = it.gps.copy(fromDetector = fromDetector, detectorFix = detectorFix)) }
        }
    }

    private suspend fun onConnected(hs: HandshakeResult, reconnect: Boolean, updateEpoch: Int) {
        if (!running || epoch != updateEpoch) return
        val id = hs.identity
        identity = id
        handshake = hs
        doseRateDerived = Capability.DOSE_RATE !in hs.capabilities
        val p = processor
        // Keyed by the storage key (bare serial for RadiaCode, so existing backgrounds keep working).
        if (p == null || p.profile.serial != id.storageKey) {
            val np = SignalProcessor(hs.profile.toModelProfile(id), SignalConfig(), settings.alarm)
            processor = np
            val saved = runSafe { store.loadBackground(id.storageKey) }.getOrNull()
            if (!running || epoch != updateEpoch) return
            if (saved != null && np.restoreBackground(restoredState(id, saved))) {
                log("background restored for ${id.storageKey}: ${fmt(saved.cps)} cps")
            }
        }
        val transport = device.state.value.transport
        recorder?.event(
            EventKinds.CONNECTED,
            payload = if (transport != null) jsonObject("serial" to id.serial, "transport" to transport.name) else jsonString("serial", id.serial),
            wallMs = clock.nowMs(),
        )
        publishBackground()
        publishDevice(device.state.value)
        maybeStartRecording()
        if (!reconnect && Capability.DEVICE_ALARM_LEVELS in hs.capabilities) {
            // The detector's levels tell which app level its own dose-rate alarms correspond to.
            if (settings.alarm.writeDeviceAlarms) post { writeDeviceAlarmsInternal() } else post { readDeviceAlarmsInternal() }
        }
    }

    private fun restoredState(id: DetectorIdentity, b: DeviceBackground): BackgroundState =
        restoredBackground(id.storageKey, id.model, b, tuning.restoredBackgroundCaptureMs)

    private suspend fun onSamples(samples: List<Sample>, sampleEpoch: Int) {
        if (!running || epoch != sampleEpoch) return
        val p = processor ?: return
        val now = clock.elapsedMs()
        val level = alarms.state.level
        val fix = chosenFix(now)?.fix
        var last: SignalSnapshot? = null
        for (s in samples) {
            // DeviceSession can already have queued a batch when a new survey starts. Its monotonic
            // timestamps predate (or share the same millisecond as) this survey's start, so it must not
            // become the new survey's first reading.
            if (s.elapsedMs <= surveyStartElapsed) continue
            val snap = p.onSample(s) ?: continue
            if (snap.elapsedMs != s.elapsedMs) continue // rejected sample (non-finite, out of order)
            last = snap
            integrateDose(s)
            history.add(snap, level)
            recent.addLast(snap)
            recorder?.append(s, fix)
            feedPeak(snap, fix)
            snap.backgroundCaptured?.let { onBackgroundCaptured(it) }
            snap.hotspotEvent?.let { ev ->
                if (ev.type == HotspotEventType.EXITED && peakOn(settings.alarm)) locatePeak(s.wallMs, auto = true)
                if (ev.type == HotspotEventType.ENTERED) {
                    peakSession.onHotspotEntered(s.wallMs)
                    log("hotspot: ${fmt(ev.peak.sigma)} σ, ×${fmt(ev.peak.ratio)}")
                    recorder?.event("hotspot", AlarmLevel.NOTICE, "{\"sigma\":${finite(ev.peak.sigma)},\"ratio\":${finite(ev.peak.ratio)}}", s.wallMs)
                }
            }
            snap.rock?.let { onRockProgress(it.phase, it.result, it.elapsedMs) }
        }
        while (recent.isNotEmpty() && now - recent.first().elapsedMs > tuning.findPeakWindowMs + 5_000) recent.removeFirst()
        // Only an accepted sample is fresh data: a batch of rejected ones (non-finite count rate …) must let the
        // no-data watchdog run, or the last value would freeze on screen while the link looks healthy.
        val snap = last ?: return
        lastDataElapsed = now
        currentSnap = snap
        deviceDoseTracker.offer(_state.value.device?.deviceDoseMicroSv, clock.nowMs())?.let {
            recorder?.event(DoseMath.DEVICE_DOSE_EVENT, AlarmLevel.NONE, DoseMath.counterPayload(it), clock.nowMs())
        }
        // Publish the reading first: whatever fails below must not freeze the value shown (UI, notification, watch)
        // while the freshness stamp above says data is flowing. A stop/start may have changed the epoch while
        // alarm routing suspended; never let this batch write into the next survey.
        if (!running || epoch != sampleEpoch) return
        _state.update { current ->
            if (!running || epoch != sampleEpoch) return@update current
            val next = current.copy(
                reading = snap.toLive(), sessionDoseMicroSv = sessionDose, history = history.points(),
                rock = if (rockActive || rockSaving) current.rock.copy(
                    running = rockActive, phase = snap.rock?.phase ?: current.rock.phase,
                    progress = snap.rock?.progress ?: current.rock.progress, elapsedMs = snap.rock?.elapsedMs ?: current.rock.elapsedMs,
                    result = snap.rock?.result ?: current.rock.result,
                ) else current.rock,
                peak = peakAfterSample(current.peak, snap),
            )
            next.copy(link = next.link.copy(state = effectiveLink(
                next,
                clock.elapsedMs(),
                if (running && epoch == sampleEpoch) device.state.value.link else LinkState.DISCONNECTED,
            )))
        }
        runAlarms(clock.elapsedMs())
        if (!running || epoch != sampleEpoch) return
        try {
            audio.onReading(
                AudioReading(
                    elapsedMs = snap.elapsedMs, cps = snap.cps, intensity = pinpointIntensity() ?: snap.intensity.toDouble(),
                    doseRateMicroSvH = snap.doseRateMicroSvH.knownOrNull(), backgroundRatio = snap.smoothedRatio ?: snap.ratio,
                    trend = snap.trend, sessionDoseMicroSv = sessionDose,
                ),
            )
        } catch (e: Exception) {
            log("audio reading failed: ${e.javaClass.simpleName}: ${e.message}")
        }
        val chosen = chosenFix(clock.elapsedMs())
        integrations.onReading(_state.value, chosen?.fix, chosen?.fromDetector == true)
        publishBackground()
    }

    /**
     * Readings the detector kept during a link gap ([DeviceUpdate.Backfill]): past data, so they go only where past
     * data belongs — the recording (positioned from the phone's fix history when a fix lies within
     * [BACKFILL_FIX_MAX_MS], otherwise without a position) and the session dose. Never the live processor, chart,
     * alarms, audio, watch or the no-data watchdog: those describe *now*.
     */
    private fun onBackfill(samples: List<Sample>) {
        if (!running) return
        for (s in samples) {
            if (s.elapsedMs <= surveyStartElapsed) continue
            val prev = prevDoseSample
            if (prev != null && s.elapsedMs <= prev.elapsedMs) continue // already covered (de-duplication)
            integrateDose(s)
            val fix = fixHistory.nearest(s.elapsedMs, BACKFILL_FIX_MAX_MS)
            recorder?.append(s, fix)
            if (backfillCount == 0) backfillFromWall = s.wallMs
            backfillToWall = s.wallMs
            backfillCount++
            if (fix != null) backfillPositioned++
        }
        _state.update { it.copy(sessionDoseMicroSv = sessionDose) }
    }

    /** Writes one session event for the backfill of the gap just closed (the recording's "backfilled" marker). */
    private fun summariseBackfill() {
        if (backfillCount == 0) return
        log("backfill: $backfillCount reading(s) from the link gap recorded, $backfillPositioned with a phone position")
        recorder?.event(
            EventKinds.BACKFILLED, AlarmLevel.NONE,
            "{\"count\":$backfillCount,\"fromWallMs\":$backfillFromWall,\"toWallMs\":$backfillToWall,\"positioned\":$backfillPositioned}",
            backfillToWall,
        )
        backfillCount = 0
        backfillPositioned = 0
    }

    private fun integrateDose(s: Sample) {
        val p = prevDoseSample
        // Never step back in time (a live sample older than replayed history): that span is already counted.
        if (p != null && s.elapsedMs <= p.elapsedMs) return
        prevDoseSample = s
        if (p == null) return
        val dt = s.elapsedMs - p.elapsedMs
        if (dt <= 0 || dt > tuning.maxDoseGapMs) return
        val d = (p.doseRateMicroSvH + s.doseRateMicroSvH) / 2 * dt / 3_600_000.0
        if (d.isFinite() && d > 0) sessionDose += d
    }

    private suspend fun onDeviceEvents(u: DeviceUpdate.DeviceEvents) {
        val degraded = appDataDegraded(clock.elapsedMs())
        for (e in u.events) {
            val alarm = AlarmRouting.deviceAlarm(e)
            alarm?.takeIf { AlarmRouting.shouldMirror(it.kind, degraded) }?.let { pendingDeviceAlarms += it }
            val name = alarm?.kind?.name ?: when (e) {
                is DetectorEvent.DeviceAlarm -> "${e.kind}_${e.level}"
                is DetectorEvent.DeviceNotice -> e.kind.name
                else -> "?"
            }
            val code = (e as? DetectorEvent.DeviceAlarm)?.vendorCode ?: (e as? DetectorEvent.DeviceNotice)?.vendorCode ?: -1
            if (alarm != null) log("device event $name${if (AlarmRouting.shouldMirror(alarm.kind, degraded)) " (mirrored)" else ""}")
            recorder?.event("device_event", AlarmLevel.NONE, "{\"code\":$code,\"name\":\"$name\"}", u.wallMs)
        }
        if (pendingDeviceAlarms.isNotEmpty()) runAlarms(clock.elapsedMs())
    }

    private fun onBackgroundCaptured(b: BackgroundState) {
        device.setSimulatorQuiet(false)
        log("background captured: ${fmt(b.cps)} ± ${fmt(b.cpsSigma)} cps, ${fmt(b.doseRateMicroSvH)} µSv/h, χ²/dof ${fmt(b.chi2PerDof)}${if (b.unsteady) " (unsteady)" else ""}")
        val serial = b.detectorSerial
        post {
            runSafe { store.saveBackground(serial, persistedBackground(b)) }
                .onFailure { log("saving background failed: ${it.message}") }
        }
        recorder?.setBackground(b.cps, b.doseRateMicroSvH, b.capturedWallMs)
        recorder?.event(EventKinds.BACKGROUND_CAPTURED, AlarmLevel.NONE, "{\"cps\":${finite(b.cps)},\"uSvH\":${finite(b.doseRateMicroSvH)}}", b.capturedWallMs)
    }

    // =============================================================================================
    // Alarms
    // =============================================================================================

    /**
     * The app's own readings can't be trusted to raise the dose-rate ladder right now: the link is not
     * CONNECTED or no sample arrived for `noDataWarnMs` (the alarm engine then freezes its detector-derived
     * rules). Device dose-rate alarms are mirrored only then (see [AlarmRouting.shouldMirror]).
     */
    private fun appDataDegraded(now: Long): Boolean {
        if (device.state.value.link != LinkState.CONNECTED) return true
        val age = dataAgeMs(now) ?: return true
        return lastDataElapsed == 0L || age >= settings.alarm.noDataWarnMs
    }


    /** Time without data for the watchdog; null when no survey runs. Bulk transfers don't count. */
    private fun dataAgeMs(now: Long): Long? {
        if (!running) return null
        val base = if (lastDataElapsed > 0) lastDataElapsed else surveyStartElapsed + tuning.initialGraceMs
        // Successful bulk transfers (spectrum reads) pause polling: that time doesn't count. A failed one does.
        return (now - base - device.pausedMsSince(base, now)).coerceAtLeast(0)
    }

    private suspend fun runAlarms(now: Long) {
        val snap = currentSnap
        val ds = device.state.value
        val pb = phoneBatteryNow
        val inputs = AlarmInputs(
            elapsedMs = now,
            // Unknown (NaN) dose → null: the dose-rate rules freeze instead of reading 0 and clearing.
            doseRateMicroSvH = snap?.doseRateMicroSvH?.knownOrNull(),
            ratio = snap?.ratio,
            backgroundKnown = snap?.background?.isKnown == true,
            sigma = snap?.sigma,
            hotspotActive = snap?.hotspot?.active,
            sessionDoseMicroSv = sessionDose,
            detectorBatteryPct = ds.batteryPct.takeIf { it >= 0 },
            detectorCharging = ds.charging == true,
            phoneBatteryPct = pb?.pct,
            phoneCharging = pb?.charging ?: false,
            // A power-off is under way: the silence is intended, never a connection-lost alarm.
            msSinceLastData = if (expectedShutdown) null else dataAgeMs(now),
            deviceEvents = pendingDeviceAlarms.toList(),
            deviceAlarmLevels = deviceAlarmLevelsFor(alarmRegisters, settings.alarm),
        )
        pendingDeviceAlarms.clear()
        val prev = alarms.state.level
        val upd = alarms.update(inputs)
        lastAlarmUpdate = now
        route(upd, prev)
    }

    private suspend fun route(upd: AlarmUpdate, prevLevel: AlarmLevel) {
        val routeEpoch = epoch
        val st = upd.state
        val phoneConn = settings.alarm.connectionAlertsEnabled
        val watchConn = settings.alarm.connectionAlertsOnWatch
        // What the phone alerts (sound, voice, vibration, heads-up) and the watch react to: with connection alerts
        // off for a device the silent link is not an alarm there. It stays in `st`, so Live, the survey
        // notification and the watch's own link display keep showing it.
        val ps = AlarmRouting.alertView(st, phoneConn)
        val ws = AlarmRouting.alertView(st, watchConn)
        val snap = currentSnap
        val ctx = AlarmRouting.Context(
            overallAfter = st.level,
            doseRateMicroSvH = snap?.doseRateMicroSvH?.knownOrNull(),
            ratio = snap?.smoothedRatio ?: snap?.ratio,
            detectorBatteryPct = device.state.value.batteryPct.takeIf { it >= 0 },
            connectionAlerts = phoneConn,
            announceReconnect = settings.alarm.announceReconnect,
        )
        var announcedPhone = false
        var announcedWatch = false
        /** Announced raises/escalations/re-alerts: worth a buzz (clears and de-escalations are not). */
        var alertingPhone = false
        var alertingWatch = false
        val wall = clock.nowMs()
        for (e in upd.events) {
            recorder?.event(
                if (e.type == AlarmEventType.CLEARED) EventKinds.ALARM_CLEARED else EventKinds.ALARM,
                e.level, AlarmRouting.eventPayload(e), wall,
            )
            log("alarm ${e.type} ${e.kind} ${e.previousLevel}→${e.level}${if (e.announce) "" else " (quiet)"}")
            if (!e.announce) continue
            val forPhone = e.kind != AlarmKind.CONNECTION || phoneConn
            val forWatch = e.kind != AlarmKind.CONNECTION || watchConn
            if (forPhone) announcedPhone = true
            if (forWatch) announcedWatch = true
            // Only news at the overall level buzzes phone and watch; a sub-level event (a hotspot NOTICE under an
            // acknowledged WARNING, a partial clear) is heard in the earbuds only and must not undo the ack.
            val raise = e.type == AlarmEventType.RAISED || e.type == AlarmEventType.ESCALATED || e.type == AlarmEventType.REALERT
            if (raise && forPhone && e.level == ps.level) alertingPhone = true
            if (raise && forWatch && e.level == ws.level) alertingWatch = true
        }
        // One batch: de-duplicated clears, most severe raise first (AlarmRouting.audioAlerts).
        for (a in AlarmRouting.audioAlerts(upd.events, ctx)) {
            try {
                audio.onAlert(a)
            } catch (ex: Exception) {
                log("audio alert failed: ${ex.message}")
            }
        }
        val changed = st.level != prevLevel
        // Delivery alone is not enough: a plain Data Layer node accepts messages even when the watch
        // app is absent. Require both the actual capability and a recent delivery to suppress the phone.
        val needLocal = (announcedPhone || announcedWatch || changed) && (ps.level != AlarmLevel.NONE || ws.level != AlarmLevel.NONE)
        val local = needLocal && watch.watchAppPresent() && watch.deliveredRecently(tuning.watchFreshMs)
        if (!running || epoch != routeEpoch) return
        if (announcedPhone || changed) {
            if (ps.level == AlarmLevel.NONE) {
                notifier.cancel()
            } else {
                // Hotspot/× background notices sound in the ears and buzz the watch; the phone only alerts for
                // WARNING+ — or for anything when the watch can't be reached over the Data Layer (bridged backup).
                val alert = alertingPhone && (ps.level >= AlarmLevel.WARNING || !local)
                // A phone notification must not carry a link alert to the watch the user switched off there.
                val keepOffWatch = !watchConn && ps.active.any { it.kind == AlarmKind.CONNECTION }
                notifier.show(ps.level, texts.alarmTitle(ps.level), alarmText(ps), alert = alert, localOnly = local || keepOffWatch)
            }
        }
        if (announcedWatch || changed) {
            if (ws.level == AlarmLevel.NONE) {
                if (prevLevel != AlarmLevel.NONE) {
                    sendWatchAlarm(AlarmMessage(AlarmLevel.NONE, texts.backToNormal()), routeEpoch.toLong())
                }
            } else if (alertingWatch || changed) {
                sendWatchAlarm(AlarmMessage(ws.level, alarmText(ws)), routeEpoch.toLong())
            }
        }
        publishAlarms(st)
        val chosen = chosenFix(clock.elapsedMs())
        for (e in upd.events) {
            val active = st.active.any { it.kind == e.kind }
            val acked = st.active.firstOrNull { it.kind == e.kind }?.acknowledged == true
            val msg = st.active.firstOrNull { it.kind == e.kind }?.let(::safeText) ?: texts.backToNormal()
            integrations.onAlarmEvent(_state.value, e.type, e.kind, e.level, e.previousLevel, active, acked, msg, wall, chosen?.fix, chosen?.fromDetector == true)
        }
    }

    /** Text for the watch alarm card / notification: the most urgent active alarm. */
    private fun alarmText(st: AlarmState): String = st.active.firstOrNull()?.let { safeText(it) } ?: texts.backToNormal()

    /** A broken translation must not cost an alarm: fall back to English. */
    private fun safeText(a: app.fieldtick.alarms.ActiveAlarm): String =
        runCatching { texts.alarmText(a) }.getOrElse { AlarmRouting.displayText(AlarmState(a.level, listOf(a))) }

    /** Alarm messages go out in order through one queue (a raise and its clear must not swap). */
    private fun sendWatchAlarm(m: AlarmMessage, messageEpoch: Long = epoch.toLong()) {
        watchOutput.trySend(WatchOutput.Alarm(m.copy(surveyEpoch = messageEpoch)))
    }

    private suspend fun deliverWatchOutput(output: WatchOutput) {
        when (output) {
            is WatchOutput.Alarm -> deliverWatchAlarm(output.message)
            is WatchOutput.Settings -> {
                withTimeoutOrNull(WATCH_SEND_TIMEOUT_MS) { watch.sendWatchSettings(output.message) }
            }
            is WatchOutput.Pinpoint -> {
                withTimeoutOrNull(WATCH_SEND_TIMEOUT_MS) { watch.sendPinpoint(output.message) }
            }
            is WatchOutput.Live -> {
                var ok = false
                try {
                    val frameEpoch = output.frame.surveyEpoch
                    val stale = !output.allowStale && frameEpoch != null && frameEpoch.toInt() != epoch
                    if (!stale) ok = withTimeoutOrNull(WATCH_SEND_TIMEOUT_MS) { watch.sendLive(output.frame) } == true
                } finally {
                    output.completion?.complete(ok)
                }
            }
        }
    }

    /** Enqueues a final frame behind every earlier alarm/live message and waits for its actual send result. */
    private suspend fun sendFinalFrame(final: LiveFrame, expectedEpoch: Int): Boolean {
        if (running || epoch != expectedEpoch) return false
        val completion = CompletableDeferred<Boolean>()
        watchOutput.trySend(WatchOutput.Live(final, completion = completion, allowStale = true))
        return withTimeoutOrNull(WATCH_SEND_TIMEOUT_MS + FINAL_FRAME_RETRY_MS) { completion.await() } == true
    }

    private suspend fun deliverWatchAlarm(m: AlarmMessage) {
        val ok = withTimeoutOrNull(WATCH_SEND_TIMEOUT_MS) { watch.sendAlarm(m) } ?: false
        if (!ok) log("watch alarm not delivered (${m.level}); the next live frame carries the level")
    }

    private fun publishAlarms(st: AlarmState) {
        _state.update {
            it.copy(
                alarms = AlarmInfo(
                    st.level,
                    st.active.map { a ->
                        AlarmItem(a.kind, a.level, safeText(a), a.acknowledged, a.levelSinceMs)
                    },
                ),
            )
        }
    }

    override fun acknowledgeAlarms() {
        post {
            val commandEpoch = epoch
            val local = if (alarms.state.level != AlarmLevel.NONE) {
                watch.watchAppPresent() && watch.deliveredRecently(tuning.watchFreshMs)
            } else {
                false
            }
            if (!running || epoch != commandEpoch) return@post
            val st = alarms.acknowledge(null, clock.elapsedMs())
            publishAlarms(st)
            val wall = clock.nowMs()
            recorder?.event("alarm_ack", st.level, "", wall)
            val chosen = chosenFix(clock.elapsedMs())
            integrations.onAlarmAcknowledged(_state.value, st.level, wall, chosen?.fix, chosen?.fromDetector == true)
            log("alarms acknowledged")
            val ns = AlarmRouting.alertView(st, settings.alarm.connectionAlertsEnabled)
            if (ns.level != AlarmLevel.NONE) {
                val keepOffWatch = !settings.alarm.connectionAlertsOnWatch && ns.active.any { it.kind == AlarmKind.CONNECTION }
                notifier.show(ns.level, texts.alarmTitle(ns.level), alarmText(ns), alert = false, localOnly = local || keepOffWatch)
            }
        }
    }

    // =============================================================================================
    // Survey loops
    // =============================================================================================

    private suspend fun tickLoop() {
        while (scope.isActive && running) {
            val tickEpoch = epoch
            guarded("alarm tick") {
                if (!running || epoch != tickEpoch) return@guarded
                val now = clock.elapsedMs()
                if (lastAlarmUpdate == Long.MIN_VALUE || now - lastAlarmUpdate >= tuning.alarmTickMs - 100) runAlarms(now)
                // The capability lookup in route() may have suspended across a stop/start.
                if (!running || epoch != tickEpoch) return@guarded
                val age = dataAgeMs(now)
                val stale = readingStale(now, _state.value.reading)
                _state.update { current ->
                    val next = current.copy(link = current.link.copy(dataAgeMs = age, readingStale = stale))
                    next.copy(link = next.link.copy(state = effectiveLink(next, now, device.state.value.link)))
                }
                if (detectorFix != null) publishPositionSource(now)
            }
            if (!running || epoch != tickEpoch) break
            guarded("health check") {
                if (running && epoch == tickEpoch) checkHealth(clock.elapsedMs())
            }
            delay(tuning.alarmTickMs)
        }
    }

    private suspend fun relayLoop() {
        while (scope.isActive && running) {
            guarded("watch relay") {
                val frame = buildFrame(_state.value)
                watchOutput.trySend(WatchOutput.Live(frame))
                relayPinpoint()
                audio.setWatchCoverage(watchCoverage())
            }
            delay(tuning.watchRelayMs)
        }
    }

    // ======================================================================================    // Output health: the user can't see the phone, so a dead output must be reported through another one.
    // =============================================================================================

    /**
     * Audio: started in the background (blocked), output not running, or TTS failed — for
     * [EngineTuning.audioHealthGraceMs] — tells the watch once per episode with a NOTICE ("Audio off – open
     * FieldTick"). Deferred while a WARNING+ alarm is active: a NOTICE message would replace that alarm's slot
     * on the watch.
     *
     * Watch: when a watch is expected ([WatchPort.watchExpected]) but nothing reached it for
     * [EngineTuning.watchLostMs], or its guard didn't arm (openWatchApp failed and no RUNNING report since),
     * the earbuds say so once; and again when it's back.
     *
     * Both are listed in [SurveyState.health] (the ongoing notification shows them while they last).
     */
    private fun checkHealth(now: Long) {
        if (!running) return
        val a = lastAudioStatus
        val audioRaw = when {
            !audioStarted -> AudioProblem.BLOCKED_IN_BACKGROUND
            !a.running -> AudioProblem.OUTPUT_DEAD
            // Failed, or re-binding after a failure: not ready for the whole grace counts, however the flag flaps.
            !a.ttsReady && (a.ttsFailed || speechFailedSinceReady) -> AudioProblem.SPEECH_FAILED
            else -> null
        }
        if (audioRaw == null) {
            audioBadSince = 0L
            audioNoticeSent = false // the episode is over
        } else if (audioRaw != audioBadKind) {
            audioBadSince = now // a new kind (e.g. blocked → just enabled, output starting) gets its own grace
        }
        audioBadKind = audioRaw
        val audioProblem = audioRaw?.takeIf { now - audioBadSince >= tuning.audioHealthGraceMs }
        if (audioProblem != null && !audioNoticeSent && alarms.state.level < AlarmLevel.WARNING) {
            audioNoticeSent = true
            log("audio problem ($audioProblem): telling the watch")
            val text = runCatching { texts.audioOffNotice() }.getOrElse { EnglishEngineTexts.audioOffNotice() }
            sendWatchAlarm(AlarmMessage(AlarmLevel.NOTICE, text))
        }

        val watchProblem = when {
            !watch.watchExpected -> null
            now - surveyStartElapsed < tuning.watchLostMs -> null
            !watch.deliveredRecently(tuning.watchLostMs) -> WatchProblem.NOT_CONNECTED
            watchOpenResult == false && watch.guardArmed() != true -> WatchProblem.GUARD_NOT_ARMED
            else -> null
        }
        if (watchProblem != announcedWatchProblem) {
            val prev = announcedWatchProblem
            announcedWatchProblem = watchProblem
            log("watch ${watchProblem ?: "back"}")
            val alert = when (watchProblem) {
                WatchProblem.NOT_CONNECTED -> AudioAlert(AlertKind.WATCH_LOST, AlarmLevel.NOTICE)
                WatchProblem.GUARD_NOT_ARMED -> AudioAlert(AlertKind.WATCH_GUARD_OFF, AlarmLevel.NOTICE)
                null -> AudioAlert(AlertKind.WATCH_RESTORED, AlarmLevel.NONE).takeIf { prev != null }
            }
            if (alert != null) {
                try {
                    audio.onAlert(alert)
                } catch (e: Exception) {
                    log("watch announcement failed: ${e.message}")
                }
            }
        }
        val health = HealthInfo(audioProblem, watchProblem)
        if (_state.value.health != health) _state.update { it.copy(health = health) }
    }

    /**
     * The reading presented ([r], from [SurveyState.reading]) is too old to show as live, judged by its own sample
     * time (defence in depth: this doesn't depend on the watchdog bookkeeping in [onSamples]/[DeviceSession]).
     * False before the first reading.
     */
    private fun readingStale(now: Long, r: LiveReading?): Boolean {
        if (!running || r == null) return false
        return now - r.elapsedMs - device.pausedMsSince(r.elapsedMs, now) >= settings.alarm.noDataWarnMs
    }

    /**
     * What the watch speaker plays (as it last reported), but only while the watch is demonstrably reachable:
     * a watch that went away must not keep the phone quiet.
     */
    private fun watchCoverage(): WatchCoverage {
        val w = watch.watchAudio.value ?: return WatchCoverage.NONE
        if (!watch.deliveredRecently(tuning.watchFreshMs)) return WatchCoverage.NONE
        return WatchCoverage(ticks = w.ticks, readings = w.readings)
    }

    /** Pushes the watch-speaker settings (mode + what to announce) to the watch. */
    private suspend fun sendWatchSettings() {
        watchOutput.trySend(WatchOutput.Settings(watchSettingsMessage(settings, lastAudioStatus.muted)))
    }

    /** The link state presented to both the phone notification and the watch, including pre-sample NO_DATA. */
    private fun effectiveLink(s: SurveyState, now: Long, transportState: LinkState): LinkState {
        // Use the session's state, not the effective state stored in [s]: once a stale reading has
        // produced NO_DATA, a fresh sample must be able to restore CONNECTED immediately.
        if (transportState != LinkState.CONNECTED) return transportState
        val r = s.reading ?: return LinkState.NO_DATA
        return if (readingStale(now, r)) LinkState.NO_DATA else LinkState.CONNECTED
    }

    private fun buildFrame(s: SurveyState): LiveFrame {
        val r = s.reading
        // A CONNECTED link with no reading yet, or with an old reading, is not live: older watch builds
        // then show "no data" too. In particular, do not show LIVE during the pre-first-sample interval.
        val link = effectiveLink(s, clock.elapsedMs(), if (running) device.state.value.link else LinkState.DISCONNECTED)
        // The watch alerts from the level in the frame too: a silent link is left out when connection alerts are
        // off (the frame's `link` still says NO_DATA, so the watch shows it without alarming).
        val frameAlarms = if (settings.alarm.connectionAlertsOnWatch) s.alarms else {
            val rest = s.alarms.active.filter { it.kind != AlarmKind.CONNECTION }
            AlarmInfo(rest.maxOfOrNull { it.level } ?: AlarmLevel.NONE, rest)
        }
        return LiveFrame(
            timestampMs = r?.wallMs ?: clock.nowMs(),
            doseRateMicroSvH = r?.doseRateMicroSvH?.toFloat() ?: Float.NaN,
            cps = r?.cps?.toFloat() ?: Float.NaN,
            cpsErrPct = r?.cpsErrPct?.toFloat() ?: Float.NaN,
            backgroundRatio = (r?.smoothedRatio ?: r?.ratio)?.toFloat() ?: Float.NaN,
            link = link,
            alarm = frameAlarms.level,
            deviceBatteryPct = s.device?.batteryPct ?: -1,
            muted = s.audio.muted,
            sigma = r?.sigma?.toFloat() ?: Float.NaN,
            trend = r?.trend ?: app.fieldtick.model.Trend.STEADY,
            sessionDoseMicroSv = s.sessionDoseMicroSv.toFloat(),
            recording = s.recording.active,
            rockProgress = if (s.rock.running) s.rock.progress.coerceIn(0f, 1f) else -1f,
            // Every alarm at the top level acknowledged (phone UI, earbuds, notification or watch): the watch stops too.
            alarmAcknowledged = frameAlarms.active.filter { it.level == frameAlarms.level }.let { top -> top.isNotEmpty() && top.all { it.acknowledged } },
            // r4: the detector's own dose counter and the session-dose threshold (watch tile / complications).
            deviceDoseMicroSv = s.device?.deviceDoseMicroSv?.toFloat() ?: Float.NaN,
            sessionDoseAlarmMicroSv = settings.alarm.takeIf { it.sessionDoseEnabled }?.sessionDoseMicroSv?.toFloat() ?: Float.NaN,
            // The watch speaker stays at alarms only while the user hears this phone in earbuds.
            phoneAudioOnHeadset = s.audio.running && !s.audio.ticksSuspended && isHeadsetRoute(s.audio.outputRoute),
            surveyEpoch = epoch.toLong(),
        )
    }

    // =============================================================================================
    // State plumbing
    // =============================================================================================

    private fun onSessionState(s: SessionState) {
        // DeviceSession has its own generation, but an already queued StateFlow emission can still belong to
        // the previous target. Do not let it overwrite the new survey's link/device state.
        if (running && s.target != target) return
        _state.update { current ->
            val next = current.copy(
                link = current.link.copy(
                    state = if (running) s.link else LinkState.DISCONNECTED,
                    reconnects = s.reconnects, attempt = s.attempt, autoConnect = s.autoConnect,
                    bluetoothOn = s.bluetoothOn, lastError = s.lastError, problem = s.problem, unneededPairing = running && s.unneededPairing,
                    transport = if (running) s.transport else null,
                ),
            )
            val transportState = if (running) s.link else LinkState.DISCONNECTED
            next.copy(link = next.link.copy(state = effectiveLink(next, clock.elapsedMs(), transportState)))
        }
        publishDevice(s)
    }

    private fun publishDevice(s: SessionState) {
        if (!running) return
        val hs = s.handshake ?: handshake ?: return
        val id = hs.identity
        _state.update {
            it.copy(
                device = DeviceInfo(
                    serial = id.serial, model = id.model, firmware = id.applicationFirmware?.version.orEmpty(),
                    firmwareBuild = id.applicationFirmware?.build.orEmpty(),
                    cpsPerMicroSvH = hs.profile.cpsPerMicroSvH, batteryPct = s.batteryPct.takeIf { b -> b >= 0 }, charging = s.charging,
                    temperatureC = s.temperatureC, deviceDoseMicroSv = s.deviceDoseMicroSv, configSource = id.extra["layouts"],
                    recordCounts = s.recordCounts, incompleteBuffers = s.incompleteBuffers, alarmRegisters = alarmRegisters,
                    driverId = id.driverId, vendor = id.vendor, sensorKind = InstalledDrivers.sensorKindOf(id), storageKey = id.storageKey, capabilities = hs.capabilities,
                    doseRateDerived = Capability.DOSE_RATE !in hs.capabilities, simulated = id.simulated,
                    bootloader = id.firmware.firstOrNull { f -> f.id == DetectorIdentity.FW_BOOTLOADER }?.version,
                ),
            )
        }
    }

    private fun publishBackground() {
        if (!running) return
        val p = processor ?: return
        val est = p.currentBackground
        val cap = p.capturedBackground
        val prog = currentSnap?.backgroundCapture
        _state.update {
            it.copy(
                background = BackgroundInfo(
                    source = est.source,
                    cps = est.cps.takeIf { est.isKnown },
                    doseRateMicroSvH = est.doseRateMicroSvH.takeIf { est.isKnown },
                    capturedAtWallMs = cap?.capturedWallMs,
                    captureProgress = prog?.progress ?: if (backgroundSettling) 0f else null,
                    captureMeanCps = prog?.meanCps,
                    unsteady = cap?.unsteady == true,
                ),
            )
        }
    }

    private fun onAudioStatus(a: AudioStatus) {
        val muteChanged = lastAudioStatus.muted != a.muted
        lastAudioStatus = a
        // The watch speaker, haptics and alarm buzz follow the phone's mute (and sound profile).
        if (muteChanged && running) post { guarded("watch settings") { sendWatchSettings() } }
        if (a.ttsReady) speechFailedSinceReady = false else if (a.ttsFailed) speechFailedSinceReady = true
        publishAudio()
    }

    private fun publishAudio() {
        val a = lastAudioStatus
        _state.update {
            it.copy(
                audio = AudioInfo(
                    muted = a.muted, mode = settings.audio.soundMode, running = a.running,
                    backgroundAudioBlocked = running && !audioStarted,
                    outputRoute = a.outputRoute, headsetConnected = a.headsetConnected, ticksSuspended = a.ticksSuspended,
                    ttsReady = a.ttsReady, ttsFailed = a.ttsFailed, speechLanguage = a.speechLanguage,
                    speechLanguageFallback = a.speechLanguageFallback, headsetButtonsActive = a.headsetButtonsActive,
                    otherMediaPlaying = a.otherMediaPlaying,
                ),
            )
        }
    }

    private fun applySettings(s: AppSettings) {
        val old = settings
        settings = s
        settingsLoaded = true
        alarms.config = s.alarm
        processor?.updateAlarmConfig(s.alarm)
        try {
            audio.applyConfig(s.audio, s.display.doseRateUnit)
        } catch (e: Exception) {
            log("audio config failed: ${e.message}")
        }
        publishAudio()
        if (peakOn(old.alarm) != peakOn(s.alarm) || old.alarm.peakLocatorAvailable != s.alarm.peakLocatorAvailable) {
            if (!peakOn(s.alarm)) {
                peakSession.stopPinpoint()
                peakSession.clear()
                pinpointLatest = null
            }
            _state.update { it.copy(peak = peakInfoFor(s.alarm)) }
        }
        if (running && watchSettingsMessage(old, lastAudioStatus.muted) != watchSettingsMessage(s, lastAudioStatus.muted)) post { guarded("watch settings") { sendWatchSettings() } }
        val thresholdsChanged = old.alarm.doseRateNotice != s.alarm.doseRateNotice ||
            old.alarm.doseRateWarning != s.alarm.doseRateWarning ||
            (!old.alarm.writeDeviceAlarms && s.alarm.writeDeviceAlarms)
        if (running && identity != null && s.alarm.writeDeviceAlarms && thresholdsChanged) post { writeDeviceAlarmsInternal() }
    }

    // =============================================================================================
    // Background
    // =============================================================================================

    override fun captureBackground() {
        post {
            val p = processor ?: return@post log("set background: no detector data yet")
            backgroundLeadJob?.cancel()
            if (target?.isSimulated == true && tuning.simulatorQuietLeadMs > 0 && device.setSimulatorQuiet(true)) {
                // Simulator only: no demo hotspots in the background capture.
                backgroundSettling = true
                backgroundLeadJob = currentCoroutineContext()[Job]
                log("simulator: holding the field at background level before the capture")
                _state.update { it.copy(background = it.background.copy(captureProgress = 0f, captureMeanCps = null)) }
                try {
                    delay(tuning.simulatorQuietLeadMs)
                } finally {
                    backgroundSettling = false
                }
            }
            p.startBackgroundCapture(clock.elapsedMs())
            log("background capture started (60 s; keep the detector away from finds)")
            _state.update { it.copy(background = it.background.copy(captureProgress = 0f, captureMeanCps = null)) }
        }
    }

    override fun finishBackgroundCaptureNow() {
        post {
            val p = processor ?: return@post
            val b = p.finishBackgroundCaptureNow(clock.nowMs())
            if (b == null) {
                log("background capture too short (< 10 s); keep it running or cancel")
                return@post
            }
            onBackgroundCaptured(b)
            _state.update { it.copy(background = it.background.copy(captureProgress = null)) }
            publishBackground()
        }
    }

    override fun cancelBackgroundCapture() {
        post {
            backgroundLeadJob?.cancel()
            backgroundLeadJob = null
            device.setSimulatorQuiet(false)
            processor?.cancelBackgroundCapture()
            _state.update { it.copy(background = it.background.copy(captureProgress = null, captureMeanCps = null)) }
            publishBackground()
        }
    }

    override fun clearBackground() {
        post {
            val commandEpoch = epoch
            val p = processor ?: return@post
            p.clearCapturedBackground()
            val serial = p.profile.serial
            val recording = recorder
            runSafe { store.clearBackground(serial) }.onFailure { log("clearing background failed: ${it.message}") }
            if (!running || epoch != commandEpoch) return@post
            recording?.setBackground(null, null, null)
            log("captured background cleared; using the automatic estimate")
            publishBackground()
        }
    }

    // =============================================================================================
    // Peak locator
    // =============================================================================================

    /** The locator works only with the master switch and the quick toggle both on. */
    private fun peakOn(a: AlarmConfig) = a.peakLocatorAvailable && a.peakLocatorEnabled

    private fun peakInfoFor(a: AlarmConfig) = PeakInfo(enabled = peakOn(a), available = a.peakLocatorAvailable)

    private fun feedPeak(snap: SignalSnapshot, fix: GeoFix?) {
        if (!peakOn(settings.alarm)) return
        if (fix != null && fix.wallMs != lastPeakFixWallMs) {
            lastPeakFixWallMs = fix.wallMs
            peakSession.onFix(app.fieldtick.signal.peak.PeakFix(fix.wallMs, fix.lat, fix.lon, fix.accuracyM.toDouble()))
        }
        val r = app.fieldtick.signal.peak.PeakReading(snap.wallMs, snap.cps, snap.cpsSigma)
        peakSession.onReading(r)
        if (snap.background.isKnown) lastBackgroundCps = snap.background.cps
        if (peakSession.pinpointActive) pinpointLatest = peakSession.pinpoint(r)
    }

    private var pinpointLatest: app.fieldtick.signal.peak.PinpointState? = null
    private val PEAK_KEEP_MS = 120_000L
    private val PEAK_REPLACE_SHARE = 0.5

    /** Pinpoint state and expiry of the estimate, folded into the state update of a sample batch. */
    private fun peakAfterSample(p: PeakInfo, snap: SignalSnapshot): PeakInfo {
        var next = p
        if (p.estimate != null && snap.wallMs - p.estimatedAtWallMs > PeakInfo.PEAK_ESTIMATE_TTL_MS && !p.pinpointActive) {
            next = next.copy(estimate = null)
        }
        if (p.pinpointActive && pinpointLatest != null && pinpointLatest !== p.pinpoint) next = next.copy(pinpoint = pinpointLatest)
        if (next.estimate != null) {
            val h = peakSession.travelHeading()
            if (h != next.travelHeadingDeg) next = next.copy(travelHeadingDeg = h)
        }
        return next
    }

    private fun pinpointIntensity(): Double? {
        val p = _state.value.peak
        if (!p.pinpointActive || !p.pinpointAudio) return null
        return pinpointLatest?.let { app.fieldtick.signal.peak.PinpointTracker.audioIntensity(it) }
    }

    private fun locatePeak(nowWall: Long, auto: Boolean) {
        if (!peakOn(settings.alarm)) return
        when (val res = peakSession.locate(nowWall, lastBackgroundCps)) {
            is app.fieldtick.signal.peak.PeakResult.Found -> {
                val e = res.estimate
                val old = _state.value.peak.estimate
                // A faint blip right after a clear peak must not replace it (a 4 sigma episode is common noise): the newer
                // estimate wins when there is none, when the old one is stale, when the user asked, or when it is not much weaker.
                if (auto && old != null && nowWall - _state.value.peak.estimatedAtWallMs < PEAK_KEEP_MS &&
                    e.peakCps - e.backgroundCps < PEAK_REPLACE_SHARE * (old.peakCps - old.backgroundCps)
                ) {
                    log("peak estimate kept: the newer episode was much weaker")
                    return
                }
                log("peak estimated: radius ${fmt(e.radiusM)} m, ${e.readings} readings, ${e.fixes} fixes")
                _state.update { it.copy(peak = it.peak.copy(estimate = e, estimatedAtWallMs = nowWall, unavailable = null, markedFindId = null)) }
                // Kept with the session (an event, no schema change) so playback and the session map can show it later.
                recorder?.event(
                    EventKinds.PEAK_ESTIMATE, AlarmLevel.NONE,
                    "{\"lat\":${e.lat},\"lon\":${e.lon},\"radiusM\":${finite(e.radiusM)},\"peakCps\":${finite(e.peakCps)}," +
                        "\"backgroundCps\":${finite(e.backgroundCps)},\"peakWallMs\":${e.peakWallMs}}",
                    nowWall,
                )
                announcePeak(e)
            }
            is app.fieldtick.signal.peak.PeakResult.Unavailable -> {
                log("peak not estimated: ${res.reason}")
                if (!auto) _state.update { it.copy(peak = it.peak.copy(unavailable = res.reason)) }
            }
        }
    }

    /** Says the estimate once (the caller only asks once per estimate); silent while muted or when speech is off. */
    private fun announcePeak(e: app.fieldtick.signal.peak.PeakEstimate) {
        if (!settings.alarm.peakLocatorSpeak || audio.isMuted || !audioStarted) return
        val fix = peakSession.lastFix() ?: return
        val g = app.fieldtick.signal.peak.PeakGuidance.from(e, fix.lat, fix.lon, peakSession.travelHeading())
        val turn = when (g.side) {
            app.fieldtick.signal.peak.PeakSide.AHEAD -> app.fieldtick.audio.speech.GuideTurn.STRAIGHT
            app.fieldtick.signal.peak.PeakSide.LEFT -> app.fieldtick.audio.speech.GuideTurn.LEFT
            app.fieldtick.signal.peak.PeakSide.RIGHT -> app.fieldtick.audio.speech.GuideTurn.RIGHT
            app.fieldtick.signal.peak.PeakSide.BEHIND -> app.fieldtick.audio.speech.GuideTurn.BEHIND
            null -> app.fieldtick.audio.speech.GuideTurn.UNKNOWN
        }
        try {
            audio.speakGuidance(app.fieldtick.audio.speech.GuidanceSpeech.PeakLocated(g.distanceM.roundToInt(), turn))
        } catch (ex: Exception) {
            log("peak announcement failed: ${ex.message}")
        }
    }

    private var pinpointOnWatch = false

    /** The pinpoint state for the watch: each relay tick while it runs, and once more when it ended. */
    private fun relayPinpoint() {
        val p = _state.value.peak
        if (!p.pinpointActive) {
            if (pinpointOnWatch) {
                pinpointOnWatch = false
                watchOutput.trySend(WatchOutput.Pinpoint(app.fieldtick.wearbridge.PinpointMessage(clock.nowMs(), active = false, surveyEpoch = epoch.toLong())))
            }
            return
        }
        pinpointOnWatch = true
        val st = p.pinpoint
        val sens = _state.value.device?.cpsPerMicroSvH?.takeIf { it > 0 }
        watchOutput.trySend(
            WatchOutput.Pinpoint(
                app.fieldtick.wearbridge.PinpointMessage(
                    timestampMs = clock.nowMs(), active = true, waiting = st == null, atPeak = st?.atPeak == true, audio = p.pinpointAudio,
                    percent = st?.percent ?: 0, holdPercent = st?.holdPercent ?: 0,
                    trend = when (st?.trend) {
                        app.fieldtick.signal.peak.PinpointTrend.HOTTER -> app.fieldtick.wearbridge.PinpointTrend.HOTTER
                        app.fieldtick.signal.peak.PinpointTrend.COLDER -> app.fieldtick.wearbridge.PinpointTrend.COLDER
                        else -> app.fieldtick.wearbridge.PinpointTrend.STEADY
                    },
                    holdDoseRateMicroSvH = if (st != null && sens != null) (st.holdCps / sens).toFloat() else Float.NaN,
                    surveyEpoch = epoch.toLong(),
                ),
            ),
        )
    }

    override fun requestPeakEstimate() {
        post { locatePeak(clock.nowMs(), auto = false) }
    }

    override fun dismissPeak() {
        post {
            peakSession.stopPinpoint()
            pinpointLatest = null
            _state.update { it.copy(peak = it.peak.copy(estimate = null, pinpointActive = false, pinpoint = null, unavailable = null)) }
        }
    }

    override suspend fun markPeakFind(): Long? = onEngine {
        val e = _state.value.peak.estimate ?: return@onEngine null
        val id = markFindInternal(null, e)
        if (id != null) {
            peakSession.stopPinpoint()
            pinpointLatest = null
            _state.update { it.copy(peak = it.peak.copy(estimate = null, pinpointActive = false, pinpoint = null, markedFindId = id)) }
        }
        id
    }

    override fun startPinpoint() {
        post {
            if (!peakOn(settings.alarm)) return@post
            val snap = currentSnap ?: return@post
            val est = _state.value.peak.estimate
            val peakCps = est?.peakCps ?: recent.maxOfOrNull { it.cps } ?: snap.cps
            val bg = est?.backgroundCps ?: snap.background.takeIf { it.isKnown }?.cps ?: lastBackgroundCps
            peakSession.startPinpoint(peakCps, bg)
            pinpointLatest = null
            _state.update { it.copy(peak = it.peak.copy(pinpointActive = true, pinpoint = null)) }
        }
    }

    override fun stopPinpoint() {
        post {
            peakSession.stopPinpoint()
            pinpointLatest = null
            _state.update { it.copy(peak = it.peak.copy(pinpointActive = false, pinpoint = null)) }
        }
    }

    override fun resetPinpointHold() {
        post { peakSession.resetPinpointHold() }
    }

    override fun setPinpointAudio(on: Boolean) {
        post { _state.update { it.copy(peak = it.peak.copy(pinpointAudio = on)) } }
    }

    // =============================================================================================
    // Audio
    // =============================================================================================

    override fun announceNow() {
        post({ audio.announceNow() }, requireRunning = false)
    }

    override fun setMuted(muted: Boolean) {
        post({
            audio.setMuted(muted)
            _state.update { it.copy(audio = it.audio.copy(muted = audio.isMuted)) }
        }, requireRunning = false)
    }

    override fun toggleMute() {
        post({
            audio.setMuted(!audio.isMuted)
            _state.update { it.copy(audio = it.audio.copy(muted = audio.isMuted)) }
        }, requireRunning = false)
    }

    // =============================================================================================
    // Recording
    // =============================================================================================

    override fun startRecording() {
        post {
            if (!running) return@post log("recording: start a survey first")
            wantRecording = true
            if (identity == null) log("recording starts when the detector connects")
            maybeStartRecording()
        }
    }

    override fun stopRecording() {
        post {
            val commandEpoch = epoch
            wantRecording = false
            val r = recorder ?: return@post
            recorder = null
            recorderStatsJob?.cancel()
        spectralJob?.cancel()
            _state.update { it.copy(recording = it.recording.copy(active = false)) }
            withContext(NonCancellable) { runSafe { r.finish() }.onFailure { log("recording finish failed: ${it.message}") } }
            if (!running || epoch != commandEpoch) return@post
            log("recording stopped (session ${r.sessionId})")
            val chosen = chosenFix(clock.elapsedMs())
            integrations.onSessionEvent(_state.value, "stopped", r.sessionId, r.startWallMs, clock.nowMs(), chosen?.fix, chosen?.fromDetector == true)
        }
    }

    private fun maybeStartRecording() {
        if (!running || !wantRecording || recorder != null || recordingStarting) return
        val id = identity ?: return
        recordingStarting = true
        post {
            val recordingEpoch = epoch
            try {
                val bg = processor?.capturedBackground
                val r = store.startRecording(
                    id.serial, id.model, id.applicationFirmware?.version.orEmpty(), settings.sharing.privateByDefault,
                    bg?.cps, bg?.doseRateMicroSvH, bg?.capturedWallMs,
                    resumeWithinMs = tuning.resumeSessionWithinMs,
                    deviceDriver = id.driverId, deviceKey = id.storageKey, firmwareBuild = id.applicationFirmware?.build,
                )
                if (!running || epoch != recordingEpoch || !wantRecording || identity != id) {
                    withContext(NonCancellable) { r.finish() }
                    return@post
                }
                recorder = r
                val transport = device.state.value.transport
                r.event(
                    EventKinds.CONNECTED,
                    payload = if (transport != null) jsonObject("serial" to id.serial, "transport" to transport.name) else jsonString("serial", id.serial),
                    wallMs = clock.nowMs(),
                )
                val started = r.startWallMs ?: clock.nowMs()
                _state.update { it.copy(recording = RecordingInfo(active = true, sessionId = r.sessionId, startedAtWallMs = started)) }
                val chosen = chosenFix(clock.elapsedMs())
                integrations.onSessionEvent(_state.value, if (r.resumed) "resumed" else "started", r.sessionId, started, clock.nowMs(), chosen?.fix, chosen?.fromDetector == true)
                recorderStatsJob = post { r.stats.collect { st -> publishRecording(r, st, started) } }
                spectralJob = post { spectralLoop(r) }
                log(if (r.resumed) "recording resumes interrupted session ${r.sessionId}" else "recording session ${r.sessionId}")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (epoch == recordingEpoch) wantRecording = false
                log("recording could not start: ${e.message}")
            } finally {
                if (epoch == recordingEpoch) recordingStarting = false
            }
        }
    }

    private fun publishRecording(r: RecorderPort, st: SessionStats, started: Long) {
        if (!running || recorder !== r) return
        _state.update {
            it.copy(
                recording = RecordingInfo(
                    active = true, sessionId = r.sessionId, startedAtWallMs = started, samples = st.sampleCount,
                    sessionDoseMicroSv = st.sessionDoseMicroSv, distanceM = st.distanceM,
                    maxDoseRateMicroSvH = st.maxDoseRate, maxCps = st.maxCps, flushFailures = st.flushFailures,
                ),
            )
        }
    }

    // =============================================================================================
    // Finds
    // =============================================================================================

    override suspend fun markFind(note: String?): Long? = onEngine { markFindInternal(note) }

    private suspend fun markFindInternal(note: String?, at: app.fieldtick.signal.peak.PeakEstimate? = null): Long? {
        if (!running || currentSnap == null) {
            log("mark find: no survey data yet")
            return null
        }
        val commandEpoch = epoch
        val recording = recorder
        val now = clock.elapsedMs()
        val window = recent.filter { now - it.elapsedMs <= tuning.findPeakWindowMs }.ifEmpty { listOfNotNull(currentSnap) }
        val peak = window.maxByOrNull { it.cps }
        val fix = chosenFix(now)?.fix?.takeIf { now - it.elapsedMs <= tuning.findFixMaxAgeMs }
        val bg = peak?.background?.takeIf { it.isKnown }
        val find = Find(
            sessionId = recording?.sessionId,
            wallMs = clock.nowMs(),
            lat = at?.lat ?: fix?.lat, lon = at?.lon ?: fix?.lon, accuracyM = at?.radiusM?.toFloat() ?: fix?.accuracyM,
            note = note ?: "",
            peakDoseRate = finite(
                at?.let { e -> _state.value.device?.cpsPerMicroSvH?.takeIf { it > 0 }?.let { e.peakCps / it } }
                    ?: window.mapNotNull { it.doseRateMicroSvH.knownOrNull() }.maxOrNull() ?: 0.0,
            ),
            peakCps = finite(at?.peakCps ?: peak?.cps ?: 0.0),
            ratio = if (at != null && at.backgroundCps > 0) (at.peakCps / at.backgroundCps).takeIf { it.isFinite() }
            else if (bg != null && peak != null) (peak.cps / bg.cps).takeIf { it.isFinite() } else null,
        ).withDefaultVisibility()
        if (!running || epoch != commandEpoch) return null
        val id = try {
            store.createFind(find)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log("saving find failed: ${e.message}")
            return null
        }
        if (!running || epoch != commandEpoch) return null
        findsCount++
        lastFind = FindRecord(id, now, fix)
        recording?.event(EventKinds.FIND, AlarmLevel.NONE, "{\"findId\":$id}", find.wallMs)
        try {
            audio.onFindMarked(findsCount)
        } catch (e: Exception) {
            log("find earcon failed: ${e.message}")
        }
        log("find #$findsCount saved (id $id${if (find.lat == null) ", no GPS fix" else ""}), peak ${fmt(find.peakCps)} cps")
        val summary = FindSummary(
            id, find.wallMs, find.lat, find.lon, find.peakDoseRate, find.peakCps, find.ratio, find.note, find.isPrivate,
        )
        _state.update {
            it.copy(
                finds = FindsInfo(
                    findsCount,
                    summary,
                ),
            )
        }
        integrations.onFind(_state.value, summary, chosenFix(now)?.fromDetector == true)
        return id
    }

    /**
     * Undo of a just-marked find. It works after the survey stopped too (the quick-capture panel keeps Undo on offer for its
     * window): the delete is the whole job and is not cancelled by a stop, and the result says whether the find is gone.
     * The survey's counters are only touched while the survey that marked the find still runs.
     */
    override suspend fun undoFind(findId: Long): Boolean {
        val callEpoch = epoch
        if (!withContext(dispatcher + NonCancellable) { store.deleteFind(findId) }) return false
        try {
            onEngine({
                if (running && epoch == callEpoch) {
                    if (lastFind?.id == findId) lastFind = null
                    findsCount = (findsCount - 1).coerceAtLeast(0)
                    _state.update { current ->
                        val finds = current.finds
                        current.copy(
                            finds = finds.copy(
                                count = (finds.count - 1).coerceAtLeast(0),
                                last = finds.last?.takeUnless { it.id == findId },
                            ),
                        )
                    }
                    log("find #$findId undone")
                }
            }, requireRunning = false)
        } catch (e: CancellationException) {
            // The survey stopped meanwhile: its counters are gone with it, and the find is deleted either way.
            currentCoroutineContext().ensureActive()
        }
        return true
    }

    // =============================================================================================
    // Rock measurement
    // =============================================================================================

    override fun startRockMeasurement() {
        post { startRockInternal(null, null) }
    }

    override fun startStandardRockMeasurement(setup: RockProtocolSetup, findId: Long?) {
        post { startRockInternal(setup, findId) }
    }

    override fun armRockProtocol(setup: RockProtocolSetup?, findId: Long?) {
        post({
            armedRockProtocol = setup
            armedRockFindId = findId
        }, requireRunning = false)
    }

    override fun speakRockPrompt(prompt: RockPrompt) {
        post({ runCatching { audio.onRockPrompt(prompt) } }, requireRunning = false)
    }

    /** Engine thread. [protocol] non-null = standard measurement (protocol counting rule and metadata). */
    private fun startRockInternal(protocol: RockProtocolSetup?, findId: Long?) {
        rockTargetFindId = findId
        run {
            val p = processor
            val started = p != null && currentSnap != null &&
                if (protocol != null) p.startRockMeasurement(RockProtocol.config(base = p.config.rock)) else p.startRockMeasurement()
            if (!started) {
                rockTargetFindId = null
                _state.update { it.copy(rock = RockInfo(error = texts.rockNoData())) }
                return log("rock measurement: no data yet")
            }
            rockActive = true
            rockSaving = false
            rockBaseline = null
            rockProtocol = protocol
            rockBackgroundCapturedAt = _state.value.background.capturedAtWallMs
                ?.takeIf { _state.value.background.source == BackgroundSource.CAPTURED }
            val token = ++rockToken
            rockLastSpokenMs = clock.elapsedMs()
            _state.update { it.copy(rock = RockInfo(running = true, phase = RockPhase.WARMUP, progress = 0f, protocol = protocol)) }
            log(if (protocol != null) "standard rock measurement started (${RockProtocol.NAME})" else "rock measurement started")
            if (protocol != null) runCatching { audio.onRockPrompt(RockPrompt.COUNTING) }
            // A detector without spectra (driver capability SPECTRUM) has no baseline to read.
            if (protocol?.supportsSpectrum == false || !hasSpectrum()) return
            // Spectrum at the start, so the saved spectrum covers the rock only (difference end − start).
            val baselineEpoch = epoch
            surveyJobs += scope.launch {
                val sp = runSafe { readDeviceSpectrum("rock baseline spectrum", false) }.getOrNull()
                if (running && epoch == baselineEpoch && token == rockToken) rockBaseline = sp
            }
        }
    }

    override fun finishRockMeasurement() {
        post {
            val p = processor ?: return@post
            if (!rockActive) return@post
            val r = p.finishRockMeasurement()
            if (r == null) {
                p.cancelRockMeasurement()
                rockActive = false
                _state.update { it.copy(rock = RockInfo(error = texts.rockStoppedInWarmup())) }
                log("rock measurement stopped during warm-up")
                return@post
            }
            saveRock(r)
        }
    }

    override fun cancelRockMeasurement() {
        post {
            processor?.cancelRockMeasurement()
            rockActive = false
            rockSaving = false
            rockProtocol = null
            rockTargetFindId = null
            _state.update { it.copy(rock = RockInfo()) }
            log("rock measurement cancelled")
        }
    }

    private fun onRockProgress(phase: RockPhase, result: RockResult?, elapsedMs: Long) {
        if (!rockActive || rockSaving) return
        if (phase == RockPhase.SETTLED && result != null) {
            saveRock(result)
            return
        }
        val now = clock.elapsedMs()
        if (phase == RockPhase.MEASURING && now - rockLastSpokenMs >= tuning.rockProgressSpeakMs) {
            rockLastSpokenMs = now
            val rel = result?.grossRelativeUncertainty?.takeIf { it.isFinite() }?.let { it * 100 }
            runCatching { audio.onRockProgress((elapsedMs / 1000).toInt(), rel) }
        }
    }

    private fun saveRock(result: RockResult) {
        if (rockSaving) return
        rockSaving = true
        rockActive = false
        processor?.cancelRockMeasurement()
        val final = result
        val recording = recorder
        val protocol = rockProtocol
        val targetFindId = rockTargetFindId
        rockTargetFindId = null
        val bgCapturedAt = rockBackgroundCapturedAt
        // Take this measurement's baseline now and invalidate a late baseline read: a new measurement started while
        // this one is still saving (wizard "Repeat") must neither lose its own baseline nor lend it to this one.
        val baseline = rockBaseline
        rockBaseline = null
        val saveToken = ++rockToken
        val saveEpoch = epoch
        /** The survey is still alive: its database writes may finish even if a repeat measurement started. */
        fun alive() = running && epoch == saveEpoch
        /** Still the latest measurement in this survey: its results may go into [SurveyState.rock]. */
        fun current() = alive() && rockToken == saveToken
        // Spectrum not known yet: no SPECTRUM_MISSING until the read has been tried.
        val firstAssessment = protocol?.let { RockProtocol.assess(it, final, bgCapturedAt, spectrumSaved = null) }
        _state.update {
            it.copy(
                rock = it.rock.copy(
                    running = false, phase = RockPhase.SETTLED, progress = 1f, result = final, assessment = firstAssessment,
                    spectrumPending = protocol?.supportsSpectrum != false && hasSpectrum(),
                ),
            )
        }
        val rel = final.grossRelativeUncertainty.takeIf { it.isFinite() }?.let { it * 100 }
        runCatching { audio.onRockSettled(final.grossMicroSvH, final.ratio, rel) }
        log("rock settled: ${fmt(final.grossMicroSvH)} µSv/h gross, net ${fmt(final.netMicroSvH)} ± ${fmt(final.netMicroSvHSigma)}")
        post {
            try {
                val (findId, findCreated) = rockFind(final, targetFindId)
                if (!alive()) return@post
                // Provenance: with no recorder session running (e.g. the wizard opened from a find
                // after recording stopped), the measurement inherits the find's session so the rock
                // stays linked to the walk it belongs to.
                val sessionId = recording?.sessionId ?: store.getFind(findId)?.sessionId
                val m = RockMeasurement(
                    findId = findId,
                    sessionId = sessionId,
                    wallMs = final.startedAtWallMs,
                    durationS = final.durationMs / 1000.0,
                    netCps = finite(final.netCps),
                    netCpsSigma = finite(final.netCpsSigma),
                    grossCps = finite(final.grossCps),
                    backgroundCps = finite(final.backgroundCps),
                    ratio = finite(final.ratio ?: 0.0),
                    contactMicroSvH = finite(final.grossMicroSvH),
                    peakCps = finite(final.peakCps),
                    deviceSerial = identity?.takeIf { it.storageKey == final.detectorSerial }?.serial ?: final.detectorSerial,
                    deviceModel = final.detectorModel,
                    deviceDriver = identity?.takeIf { it.storageKey == final.detectorSerial }?.driverId ?: DEFAULT_DRIVER,
                    deviceKey = final.detectorSerial,
                    cpsPerMicroSvH = finite(final.cpsPerMicroSvH),
                    settled = final.settled,
                    // Without a known background "net" is really gross: score 0 ranks it after every subtracted
                    // measurement (contactMicroSvH keeps the value).
                    score = if (final.backgroundKnown) finite(final.score.netMicroSvH) else 0.0,
                    backgroundKnown = final.backgroundKnown,
                ).withProtocol(protocol, firstAssessment, final, bgCapturedAt)
                val rockId = store.saveRock(m)
                if (!alive()) return@post
                recording?.event("rock", AlarmLevel.NONE, "{\"rockId\":$rockId,\"findId\":${findId ?: "null"}}", clock.nowMs())
                if (current()) _state.update { it.copy(rock = it.rock.copy(savedRockId = rockId, savedFindId = findId, savedFindCreated = findCreated)) }
                log("rock measurement saved (id $rockId, find $findId)")
                val rockSpectrum = if (protocol?.supportsSpectrum == false || !hasSpectrum()) null else saveRockSpectrum(final, findId, baseline)
                if (!alive()) return@post
                val spectrumId = rockSpectrum?.id
                if (current()) _state.update { it.copy(rock = it.rock.copy(savedSpectrumId = spectrumId)) }
                if (protocol != null) {
                    // Only a rock-only (baseline-subtracted) spectrum describes this rock.
                    val rockOnly = rockSpectrum?.takeIf { it.rockOnly && it.id != null }
                    val hint = rockOnly?.let { classify(it.spectrum).first }
                    if (!alive()) return@post
                    val assessment = RockProtocol.assess(protocol, final, bgCapturedAt, spectrumSaved = rockOnly != null)
                    runSafe { store.updateRock(m.copy(id = rockId).withProtocol(protocol, assessment, final, bgCapturedAt).withHint(hint, rockOnly?.spectrum, spectrumId)) }
                        .onFailure { log("updating rock protocol data failed: ${it.message}") }
                    if (current()) _state.update { it.copy(rock = it.rock.copy(assessment = assessment, hint = hint, spectrumPending = false)) }
                    log("standard rock measurement: compliant=${assessment.compliant} flags=${assessment.flags}")
                    runCatching { audio.onRockPrompt(RockPrompt.DONE) }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                log("saving rock measurement failed: ${e.message}")
                if (current()) _state.update { it.copy(rock = it.rock.copy(error = texts.rockNotSaved(e.message ?: e.javaClass.simpleName))) }
            } finally {
                // A measurement started meanwhile owns these now.
                if (current()) {
                    rockSaving = false
                    rockProtocol = null
                    _state.update { if (it.rock.spectrumPending) it.copy(rock = it.rock.copy(spectrumPending = false)) else it }
                }
            }
        }
    }

    private fun RockMeasurement.withProtocol(
        protocol: RockProtocolSetup?,
        assessment: RockAssessment?,
        r: RockResult,
        bgCapturedAt: Long?,
    ): RockMeasurement {
        if (protocol == null || assessment == null) return this
        return copy(
            protocolVersion = RockProtocol.VERSION,
            compliant = assessment.compliant,
            protocolFlags = assessment.mask,
            geometry = protocol.geometry.name,
            caseOn = protocol.caseOn,
            bagged = protocol.bagged,
            targetDurationS = RockProtocol.DEFAULT_LIMITS.minAccumulatedMs / 1000.0,
            accumulatedS = r.accumulatedMs / 1000.0,
            backgroundSource = r.backgroundSource.name,
            backgroundAgeS = bgCapturedAt?.let { ((r.startedAtWallMs - it) / 1000.0).coerceAtLeast(0.0) },
            searchPeakCps = protocol.searchPeakCps?.let(::finite),
            stabilityMaxDeviation = r.stability?.maxRelativeDeviation?.let(::finite),
            repeatOfRockId = protocol.repeatOfRockId,
        )
    }

    private fun RockMeasurement.withHint(hint: IsotopeHint?, sp: Spectrum?, spectrumId: Long?): RockMeasurement {
        val live = sp?.durationS?.toDouble() ?: 0.0
        fun share(series: Series) = hint?.component(series)?.share?.takeIf { it.isFinite() }
        fun window(w: app.fieldtick.signal.spectrum.RoiResult?) = w?.takeIf { it.available && live > 0 }?.netCps(live)?.takeIf { it.isFinite() }
        return copy(
            spectrumId = spectrumId,
            isotopeHint = hint?.hint?.name,
            hintConfidence = hint?.confidence?.name,
            kWindowCps = window(hint?.windows?.potassium),
            uWindowCps = window(hint?.windows?.uranium),
            thWindowCps = window(hint?.windows?.thorium),
            kShare = share(Series.K40),
            uShare = share(Series.U238),
            thShare = share(Series.TH232),
        )
    }

    /** The requested find, or the latest recent nearby find (created = false), else a new find for this rock. */
    private suspend fun rockFind(r: RockResult, targetFindId: Long? = null): Pair<Long, Boolean> {
        val findEpoch = epoch
        val recording = recorder
        fun ensureCurrent() {
            if (!running || epoch != findEpoch) throw CancellationException("rock find belongs to a stopped survey")
        }
        ensureCurrent()
        if (targetFindId != null && store.getFind(targetFindId) != null) {
            ensureCurrent()
            return targetFindId to false
        }
        ensureCurrent()
        val now = clock.elapsedMs()
        val fix = chosenFix(now)?.fix?.takeIf { now - it.elapsedMs <= tuning.findFixMaxAgeMs }
        val lf = lastFind
        if (lf != null && now - lf.elapsedMs <= tuning.rockFindLinkMs) {
            val a = lf.fix
            val near = a == null || fix == null || a.distanceTo(fix) <= tuning.rockFindLinkM
            if (near) return lf.id to false
        }
        val find = Find(
            sessionId = recording?.sessionId,
            wallMs = clock.nowMs(),
            lat = fix?.lat, lon = fix?.lon, accuracyM = fix?.accuracyM,
            note = texts.rockFindNote(),
            peakDoseRate = finite(r.peakMicroSvH),
            peakCps = finite(r.peakCps),
            ratio = r.ratio?.takeIf { it.isFinite() },
        ).withDefaultVisibility()
        val id = store.createFind(find)
        ensureCurrent()
        findsCount++
        lastFind = FindRecord(id, now, fix)
        _state.update {
            it.copy(
                finds = FindsInfo(
                    findsCount,
                    FindSummary(id, find.wallMs, find.lat, find.lon, find.peakDoseRate, find.peakCps, find.ratio, find.note, find.isPrivate),
                ),
            )
        }
        return id to true
    }

    /** Group level during a group outing, otherwise the "new finds are private" setting (Private or Public). */
    private suspend fun Find.withDefaultVisibility(): Find =
        if (store.inGroupOuting()) withVisibility(FindVisibility.GROUP) else copy(isPrivate = settings.sharing.privateByDefault)

    /** A rock spectrum as stored ([id] null when saving failed); [rockOnly] = baseline-subtracted. */
    private class RockSpectrum(val id: Long?, val spectrum: Spectrum, val rockOnly: Boolean)

    private suspend fun saveRockSpectrum(r: RockResult, findId: Long?, base: Spectrum?): RockSpectrum? {
        val spectrumEpoch = epoch
        val id = identity
        val end = runSafe { readDeviceSpectrum("rock spectrum", false) }
            .onFailure { log("rock spectrum not read: ${it.message}") }.getOrNull() ?: return null
        if (!running || epoch != spectrumEpoch) return null
        val sp = spectrumDiff(end, base)
        // Without a usable baseline this is everything since the detector's last spectrum reset.
        val rockOnly = sp !== end
        val now = clock.nowMs()
        val savedId = runSafe {
            store.saveSpectrum(
                SpectrumSnapshot(
                    sessionId = recorder?.sessionId, findId = findId,
                    startWallMs = now - sp.durationS * 1000, endWallMs = now, realTimeS = sp.durationS.toDouble(),
                    a0 = sp.a0, a1 = sp.a1, a2 = sp.a2, counts = sp.counts,
                    deviceSerial = id?.serial ?: r.detectorSerial, deviceModel = id?.model ?: r.detectorModel,
                    deviceDriver = id?.driverId ?: DEFAULT_DRIVER, deviceKey = id?.storageKey ?: r.detectorSerial,
                    name = texts.rockSpectrumName(rockOnly),
                ).copy(a3 = sp.a3, calibration = sp.provenance),
            )
        }.onFailure { log("saving rock spectrum failed: ${it.message}") }.getOrNull()
        if (!running || epoch != spectrumEpoch) return null
        return RockSpectrum(savedId, sp, rockOnly)
    }

    // =============================================================================================
    // Spectrum
    // =============================================================================================

    override suspend fun readSpectrum(accumulated: Boolean): Result<Spectrum> = onEngine {
        val commandEpoch = epoch
        _state.update { it.copy(spectrum = it.spectrum.copy(busy = true, error = null)) }
        val r = runSafe { readDeviceSpectrum(if (accumulated) "accumulated spectrum" else "spectrum", accumulated) }
        r.onSuccess { sp ->
            val (hint, subtracted) = classify(sp)
            if (!running || epoch != commandEpoch) return@onSuccess
            _state.update {
                it.copy(spectrum = SpectrumInfo(sp, accumulated, clock.nowMs(), hint, subtracted, busy = false))
            }
        }.onFailure { e ->
            if (!running || epoch != commandEpoch) return@onFailure
            _state.update { it.copy(spectrum = it.spectrum.copy(busy = false, error = e.message)) }
        }
        r
    }

    override suspend fun resetSpectrum(): Result<Unit> = onEngine {
        val commandEpoch = epoch
        runSafe { gated(DetectorCommand.ResetSpectrum, "spectrum reset") }
            .onSuccess {
                if (running && epoch == commandEpoch) _state.update { it.copy(spectrum = SpectrumInfo()) }
            }
    }

    override suspend fun saveSpectrumSnapshot(name: String, isBackground: Boolean, accumulated: Boolean): Result<Long> = onEngine {
        val commandEpoch = epoch
        val id = identity ?: throw DetectorStateException("not connected")
        val recording = recorder
        runSafe {
            val sp = readDeviceSpectrum(if (accumulated) "accumulated spectrum snapshot" else "spectrum snapshot", accumulated)
            if (!running || epoch != commandEpoch || identity?.storageKey != id.storageKey) {
                throw CancellationException("spectrum snapshot belongs to a stopped survey")
            }
            val now = clock.nowMs()
            val snap = SpectrumSnapshot(
                sessionId = recording?.sessionId, startWallMs = now - sp.durationS * 1000, endWallMs = now,
                realTimeS = sp.durationS.toDouble(), a0 = sp.a0, a1 = sp.a1, a2 = sp.a2, counts = sp.counts,
                deviceSerial = id.serial, deviceModel = id.model, name = name, isBackground = isBackground,
                deviceDriver = id.driverId, deviceKey = id.storageKey,
            ).copy(a3 = sp.a3, calibration = sp.provenance)
            val sid = store.saveSpectrum(snap)
            if (!running || epoch != commandEpoch || identity?.storageKey != id.storageKey) {
                throw CancellationException("spectrum snapshot was saved after the survey changed")
            }
            if (isBackground) {
                backgroundSpectrumGen++
                backgroundSpectrum = id.storageKey to snap.copy(id = sid)
            }
            log("spectrum saved (id $sid${if (accumulated) ", accumulated" else ""}${if (isBackground) ", background" else ""})")
            sid
        }.onFailure { log("saving spectrum failed: ${it.message}") }
    }

    /**
     * Forgets the cached background spectrum: the next classification reloads the detector's latest one.
     * Called on every [SurveyStore.backgroundSpectraChanges] emission (any thread).
     */
    fun invalidateBackgroundSpectrum(): Job = post({ invalidateBackgroundSpectrumInternal() }, requireRunning = false)

    private fun invalidateBackgroundSpectrumInternal() {
        backgroundSpectrumGen++
        backgroundSpectrum = null
    }

    private suspend fun backgroundSpectrumFor(serial: String): SpectrumSnapshot? {
        backgroundSpectrum?.let { (s, sp) -> if (s == serial) return sp }
        val gen = backgroundSpectrumGen
        val spectrumEpoch = epoch
        val r = runSafe { store.latestBackgroundSpectrum(serial) }
        val sp = r.getOrNull()
        // A failed read, an invalidation, or a survey change is used once but not cached.
        if (r.isSuccess && gen == backgroundSpectrumGen && running && epoch == spectrumEpoch) {
            backgroundSpectrum = serial to sp
        }
        return sp
    }

    private suspend fun classify(sp: Spectrum): Pair<IsotopeHint?, Boolean> {
        val serial = identity?.storageKey
        val bg = serial?.let { backgroundSpectrumFor(it) }
        return withContext(computeDispatcher) {
            runCatching {
                val live = sp.durationS.toDouble()
                if (live <= 0.0 || sp.counts.isEmpty()) return@runCatching null to false
                // Stored (lower-edge) coefficients to the analysis' channel-centre calibration.
                val data = SpectrumData.fromCounts(sp.counts, live, sp.calibration)
                val bgData = bg?.takeIf { it.counts.size == sp.counts.size && (it.liveTimeS ?: it.realTimeS) > 0 }
                    ?.let { SpectrumData.fromCounts(it.counts, it.liveTimeS ?: it.realTimeS, EnergyCalibration.fromStored(it.calibrationCoefficients())) }
                val input = bgData?.let { data.subtractBackground(it) } ?: data
                IsotopeClassifier.classify(input) to (bgData != null)
            }.getOrElse { null to false }
        }
    }

    // =============================================================================================
    // Detector controls
    // =============================================================================================

    /**
     * Spectrum along the walk: while [r] records, a [SpectralTrackRecorder] reads the detector's spectrum every few seconds
     * and stores the difference as one slice. Runs in its own coroutine (a read suspends it, never the tick, alarm or sample
     * paths) and reads only when [spectralBlocked] allows. Switching the setting off and on again starts a fresh baseline.
     */
    private suspend fun spectralLoop(r: RecorderPort) {
        val loopEpoch = epoch
        var rec: SpectralTrackRecorder? = null
        while (running && epoch == loopEpoch && recorder === r) {
            val enabled = settings.map.spectraAlongWalk && hasSpectrum() && device.state.value.link == LinkState.CONNECTED
            if (!enabled) {
                rec = null
            } else {
                val active = rec ?: SpectralTrackRecorder(
                    sessionId = r.sessionId,
                    intervalS = { settings.map.spectraIntervalS },
                    elapsedMs = clock::elapsedMs, wallMs = clock::nowMs,
                    blocked = ::spectralBlocked,
                    read = { readDeviceSpectrum("spectrum along the walk", false) },
                    save = { row -> runSafe { store.saveSessionSpectrum(row) }.getOrDefault(false) },
                    log = ::log,
                ).also { rec = it }
                guarded("spectrum along the walk") { active.tick() }
            }
            delay(SPECTRAL_TICK_MS)
        }
    }

    /** Live data first: no spectrum read during an alarm, a hotspot, a rock measurement, another bulk transfer, or while a poll is late. */
    private fun spectralBlocked(now: Long): SpectralSkip? {
        val lateMs = maxOf(SPECTRAL_MIN_LATE_MS, 2 * (device.capabilities?.nominalReadingIntervalMs ?: 0L))
        return when {
            device.state.value.link != LinkState.CONNECTED -> SpectralSkip.LINK
            alarms.state.level != AlarmLevel.NONE -> SpectralSkip.ALARM
            currentSnap?.hotspot?.active == true -> SpectralSkip.HOTSPOT
            rockActive || rockSaving -> SpectralSkip.ROCK
            device.bulkActive || _state.value.spectrum.busy -> SpectralSkip.BUSY
            (dataAgeMs(now) ?: Long.MAX_VALUE) > lateMs -> SpectralSkip.DATA_LATE
            else -> null
        }
    }

    /** The connected detector reads spectra ([Capability.SPECTRUM]). */
    private fun hasSpectrum(): Boolean = handshake?.capabilities?.contains(Capability.SPECTRUM) == true

    /** Reads a spectrum through the driver (bulk). Fails without [Capability.SPECTRUM], or on a truncated read. */
    private suspend fun readDeviceSpectrum(name: String, accumulated: Boolean): Spectrum {
        val commandEpoch = epoch
        val expectedIdentity = identity ?: throw DetectorStateException("$name: not connected")
        val capabilities = handshake?.capabilities
        val d = device.execute(DetectorCommand.ReadSpectrum(accumulated), name)
        if (!running || epoch != commandEpoch || identity?.storageKey != expectedIdentity.storageKey) {
            throw CancellationException("$name completed after the survey changed")
        }
        val read = Spectrum.of(d, capabilities?.spectrum?.channels)
        // The user's own calibration (wizard) replaces the detector's coefficients, so the plot, isotope hint,
        // saved snapshots and exports all use the same energy axis. It replaces *every* term: the wizard fits at most a
        // quadratic, so a detector's cubic a3 (KC761) is deliberately set to 0 rather than mixed with the new terms
        // (a quadratic fitted on the old axis plus the old a3 would be neither calibration). The provenance keeps the
        // detector's own coefficients and says whether they changed since the in-app calibration was made (stale).
        val key = expectedIdentity.storageKey
        val own = if (read.truncated) null else spectrumCalibration.override(key, read.channels)
        val sp = if (own == null) read else {
            val record = spectrumCalibration.activeRecord(key, read.channels)
            val device = read.coefficients
            read.copy(
                a0 = own.getOrElse(0) { 0.0 }, a1 = own.getOrElse(1) { 0.0 }, a2 = own.getOrElse(2) { 0.0 }, a3 = own.getOrElse(3) { 0.0 },
                provenance = CalibrationProvenance(
                    CalibrationSourceKind.IN_APP, record?.id, record?.version, record?.createdWallMs, device,
                    stale = record != null && app.fieldtick.detector.calibration.isStale(record, device),
                ),
            )
        }
        if (sp.truncated) throw DetectorStateException("$name: incomplete (${sp.channels} channels)")
        return sp
    }

    /** Runs [command] if the connected detector supports it; otherwise fails at once without touching the link. */
    private suspend fun <R> gated(
        command: DetectorCommand<R>,
        name: String = command.name,
        allowEpochChange: Boolean = false,
    ): R {
        val commandEpoch = epoch
        val expectedIdentity = identity ?: throw DetectorStateException("$name: not connected")
        if (!running) throw DetectorStateException("$name: not connected")
        val caps = device.capabilities ?: throw DetectorStateException("$name: not connected")
        if (!caps.supports(command)) throw UnsupportedCapabilityException(command.name, command.requires - caps.supported)
        val result = device.execute(command, name)
        if (!allowEpochChange && (!running || epoch != commandEpoch || identity?.storageKey != expectedIdentity.storageKey)) {
            throw CancellationException("$name completed after the survey changed")
        }
        return result
    }

    override suspend fun <R> executeDetector(command: DetectorCommand<R>): Result<R> = onEngine { runSafe { gated(command) } }

    /**
     * Turns the detector off. Arms the expected disconnect first (no connection-lost alarm, no NO_DATA reconnect,
     * no auto-reconnect: [DeviceSession.expectShutdown]) and disarms it when the command fails. The session then
     * reports [DeviceUpdate.PoweredOff] and the survey ends through the normal stop path.
     */
    override suspend fun powerOffDetector(): Result<app.fieldtick.detector.PowerOffResult> {
        if (!running || device.capabilities == null) return Result.failure(DetectorStateException("power off: not connected"))
        val commandEpoch = epoch
        expectedShutdown = true
        device.expectShutdown(true)
        val r = runSafe { gated(DetectorCommand.PowerOff(confirm = true), allowEpochChange = true) }
        // Set here, not only on DeviceUpdate.PoweredOff: the controller stops the survey right after this returns,
        // which can drop that update (new generation / not running). stopLocked keeps the flag; startLocked resets it.
        r.onSuccess {
            if (running && epoch == commandEpoch) _state.update { it.copy(detectorPoweredOff = true) }
        }
        r.onFailure { e ->
            if (running && epoch == commandEpoch) {
                expectedShutdown = false
                device.expectShutdown(false)
                log("power off failed: ${e.message}")
            }
        }
        return r
    }

    /** Re-reads the detector's alarm registers (after the user changed a level by hand). */
    override suspend fun refreshDeviceAlarms(): Result<DeviceAlarmState> = onEngine { readDeviceAlarmsInternal() }

    override fun locatorBeep() {
        post { runSafe { gated(DetectorCommand.LocatorBeep, "locator beep") } }
    }

    override suspend fun syncDeviceTime(): Result<Unit> =
        onEngine { runSafe { gated(DetectorCommand.SyncTime(LocalDateTime.now()), "time sync") } }

    override suspend fun resetDeviceDose(): Result<Unit> =
        onEngine { runSafe { gated(DetectorCommand.ResetDose, "dose reset") } }

    override suspend fun setDeviceDisplay(brightness: Int?, autoOffS: Int?): Result<Unit> =
        onEngine { runSafe { gated(DetectorCommand.SetDisplay(brightness, autoOffS), "display settings") } }

    override suspend fun setDeviceSound(on: Boolean): Result<Unit> =
        onEngine { runSafe { gated(DetectorCommand.SetSoundEnabled(on), "device sound ${if (on) "on" else "off"}") } }

    override suspend fun setDeviceVibration(on: Boolean): Result<Unit> =
        onEngine { runSafe { gated(DetectorCommand.SetVibrationEnabled(on), "device vibration ${if (on) "on" else "off"}") } }

    override suspend fun writeDeviceAlarms(): Result<DeviceAlarmState> = onEngine { writeDeviceAlarmsInternal() }

    /** Reads (never writes) the detector's alarm levels, so mirrored device alarms map to the right level. */
    private suspend fun readDeviceAlarmsInternal(): Result<DeviceAlarmState> {
        val commandEpoch = epoch
        val r = runSafe { gated(DetectorCommand.ReadDeviceAlarms, "device alarm registers") }
            .map { DeviceAlarmState(it) }
            .onSuccess {
                if (running && epoch == commandEpoch) {
                    alarmRegisters = it
                    log("device alarm settings: ${it.settings}")
                }
            }
            .onFailure { e ->
                if (running && epoch == commandEpoch) log("device alarm registers not read: ${e.message}")
            }
        if (running && epoch == commandEpoch) publishDevice(device.state.value)
        return r
    }

    private suspend fun writeDeviceAlarmsInternal(): Result<DeviceAlarmState> {
        val commandEpoch = epoch
        val caps = device.capabilities ?: return Result.failure(DetectorStateException("device backup alarms: not connected"))
        val target = backupAlarmSettings(settings.alarm, caps)
        if (target == null) {
            // No dose-rate levels of its own: nothing to write (the Alarms screen says so). Levels of other quantities
            // are still read; without any, nothing touches the link.
            log("device backup alarms: not supported by this detector")
            if (Capability.DEVICE_ALARM_LEVELS in caps) return readDeviceAlarmsInternal()
            return Result.failure(UnsupportedCapabilityException("WriteDeviceAlarms", setOf(Capability.DEVICE_ALARM_LEVELS)))
        }
        val r = runSafe { gated(DetectorCommand.WriteDeviceAlarms(target), "device backup alarms") }
            .map { DeviceAlarmState(it, backupAlarmsWritten = true) }
        r.onSuccess {
            if (running && epoch == commandEpoch) {
                alarmRegisters = it
                log("device backup alarms: ${it.settings}")
            }
        }.onFailure { e ->
            if (running && epoch == commandEpoch) {
                alarmRegisters = (alarmRegisters ?: DeviceAlarmState()).copy(error = e.message)
            }
        }
        if (running && epoch == commandEpoch) publishDevice(device.state.value)
        return r
    }

    // =============================================================================================
    // Watch
    // =============================================================================================

    override suspend fun pingWatch(): Long? = watch.ping()

    /** A watch action (Data Layer). Any thread. */
    fun onWatchAction(a: WatchAction) {
        post {
            log("watch action: $a")
            when (a) {
                WatchAction.ANNOUNCE -> audio.announceNow()
                WatchAction.MUTE_TOGGLE -> {
                    audio.setMuted(!audio.isMuted)
                    _state.update { it.copy(audio = it.audio.copy(muted = audio.isMuted)) }
                }
                WatchAction.MARK_FIND -> markFindInternal(texts.findNoteFromWatch())
                WatchAction.ACK_ALARM -> acknowledgeAlarms()
                WatchAction.SET_BACKGROUND -> captureBackground()
                WatchAction.LOCATOR_BEEP -> locatorBeep()
                WatchAction.TOGGLE_RECORDING -> if (recorder != null || wantRecording) stopRecording() else startRecording()
                WatchAction.EXIT_PINPOINT -> {
                    peakSession.stopPinpoint()
                    pinpointLatest = null
                    _state.update { it.copy(peak = it.peak.copy(pinpointActive = false, pinpoint = null)) }
                }
                // The watch has one button: start, or finish a running measurement.
                // While the standard-measurement wizard is open it starts a standard measurement.
                WatchAction.START_ROCK_MEASUREMENT -> when {
                    rockActive -> finishRockMeasurement()
                    armedRockProtocol != null -> startRockInternal(armedRockProtocol, armedRockFindId)
                    else -> startRockMeasurement()
                }
            }
        }
    }

    // =============================================================================================

    private fun SignalSnapshot.toLive() = LiveReading(
        elapsedMs = elapsedMs, wallMs = wallMs, cps = cps, cpsErrPct = cpsErrPct, cpsSigma = cpsSigma,
        doseRateMicroSvH = doseRateMicroSvH, smoothedCps = smoothedCps, smoothedDoseRateMicroSvH = smoothedDoseRateMicroSvH,
        ratio = ratio, smoothedRatio = smoothedRatio, sigma = sigma, trend = trend, intensity = intensity,
        hotspotActive = hotspot.active, hotspotPeak = hotspot.peak,
        doseRateErrPct = doseRateErrPct, smoothedCpsErrPct = smoothedCpsErrPct, smoothedDoseRateErrPct = smoothedDoseRateErrPct,
    )

    private fun describe(t: Target) = when (t) {
        is Target.Ble -> "${t.name} ${t.address} [${t.driverId}]"
        is Target.Usb -> "${t.name} USB ${"%04X:%04X".format(t.vendorId, t.productId)} [${t.driverId}]"
        is Target.Spp -> "${t.name} ${t.address} [${t.driverId}]"
        is Target.Lan -> "${t.name} ${t.url ?: "${t.host}:${t.port}"} [${t.driverId}]"
        is Target.Audio -> "${t.inputName} (${t.inputKey}) [${t.driverId}]"
        Target.Simulator -> "simulator"
        is Target.DriverSimulator -> "${t.driverId} simulator"
    }

    companion object {
        /**
         * A replayed (backfilled) reading takes the phone fix nearest in time if it is at most this far off — the
         * recording's own limit for attaching a fix to a sample. Beyond it the reading is recorded without a position.
         */
        const val BACKFILL_FIX_MAX_MS = 10_000L

        /** Difference of two device spectra (end − start), or [end] if they are not comparable (reset in between). */
        fun spectrumDiff(end: Spectrum, start: Spectrum?): Spectrum {
            if (start == null || start.counts.size != end.counts.size || end.durationS < start.durationS) return end
            val c = LongArray(end.counts.size) { end.counts[it] - start.counts[it] }
            if (c.any { it < 0 }) return end
            return end.copy(durationS = end.durationS - start.durationS, counts = c)
        }

        const val WATCH_SEND_TIMEOUT_MS = 8_000L
        /** How often the spectrum-along-the-walk loop looks whether a read is due and allowed. */
        const val SPECTRAL_TICK_MS = 1_000L
        /** A spectrum read waits while the newest reading is older than this (or twice the detector's own interval). */
        const val SPECTRAL_MIN_LATE_MS = 2_500L
        const val RECORDER_FINISH_TIMEOUT_MS = 10_000L
        const val FINAL_FRAME_ATTEMPTS = 4
        const val FINAL_FRAME_RETRY_MS = 1_500L

        internal fun finite(v: Double): Double = if (v.isFinite()) v else 0.0

        /** A measured value, or null when unknown (NaN/∞; negative dose rates are not measurements either). */
        internal fun Double.knownOrNull(): Double? = takeIf { it.isFinite() && it >= 0.0 }

        /**
         * App levels of the detector's dose-rate alarm levels 1/2 as read back / written (µSv/h);
         * null (= the alarm engine's default mapping) when neither level is known.
         */
        internal fun deviceAlarmLevelsFor(r: DeviceAlarmState?, config: AlarmConfig): Map<DeviceAlarmKind, AlarmLevel>? {
            val l1 = r?.doseRateLevel1MicroSvH
            val l2 = r?.doseRateLevel2MicroSvH
            if (l1 == null && l2 == null) return null
            return DeviceAlarmLevels.forDoseRateRegisters(l1, l2, config)
        }

        /** Every alarm source the detector can beep/vibrate for, without clicks and button beeps. */
        val ALARMS_ONLY: Set<AlertSource> = app.fieldtick.detector.BackupAlarms.ALARMS_ONLY

        /**
         * The detector's backup alarm configuration: its dose-rate levels = the app's NOTICE / WARNING thresholds,
         * clicks off, alarm sound + vibration on, so a detector whose phone link died still beeps at the first
         * safety level. The engine mirrors the resulting device alarms only while its own data is stale (see
         * `AlarmRouting.shouldMirror`), at the app level the levels correspond to.
         */
        internal fun backupAlarmSettings(config: AlarmConfig, caps: app.fieldtick.detector.Capabilities): DeviceAlarmSettings? =
            // One source of truth with the Alarms screen's description (only what the detector supports).
            app.fieldtick.detector.BackupAlarms.plan(config.doseRateNotice, config.doseRateWarning, caps)

        /** What is persisted for a captured background (σ and capture length too, so a restore keeps its precision). */
        internal fun persistedBackground(b: BackgroundState) = DeviceBackground(
            cps = b.cps, microSvH = b.doseRateMicroSvH, capturedAt = b.capturedWallMs,
            cpsSigma = b.cpsSigma.takeIf { it.isFinite() && it >= 0 },
            captureDurationS = (b.durationMs / 1000.0).takeIf { it > 0 },
        )

        /**
         * A persisted background as a [BackgroundState]: its stored σ, else √(cps / t) from its stored capture
         * length, else (legacy entries) from [legacyCaptureMs].
         */
        internal fun restoredBackground(serial: String, model: String, b: DeviceBackground, legacyCaptureMs: Long): BackgroundState {
            val durationS = b.captureDurationS?.takeIf { it.isFinite() && it > 0 } ?: (legacyCaptureMs / 1000.0)
            val cpsSigma = b.cpsSigma?.takeIf { it.isFinite() && it >= 0 } ?: sqrt(b.cps.coerceAtLeast(0.0) / durationS)
            val doseSigma = if (b.cps > 0) b.microSvH * cpsSigma / b.cps else 0.0
            return BackgroundState(serial, model, b.cps, cpsSigma, b.microSvH, doseSigma, (durationS * 1000).toLong(), b.capturedAt)
        }
        private fun fmt(v: Double) = if (v.isFinite()) String.format(java.util.Locale.ROOT, "%.2f", v) else "–"
        /** Event payloads are built as JSON objects so a reason with a line break or quote cannot break the document. */
        private fun jsonString(key: String, value: String) = jsonObject(key to value)
        private fun jsonObject(vararg pairs: Pair<String, String>): String =
            buildJsonObject { for ((k, v) in pairs) put(k, v) }.toString()
    }
}
