package app.fieldtick.car

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The car session over the survey engine (docs/design/CAR_MODE.md): IDLE -> DRIVING -> SUMMARY. All survey logic of
 * the phone's car screen and of Android Auto is here; front-ends only call [CarCommands] and read [state].
 *
 * Never connects a detector and never starts anything on its own. Cues go through [CarAlertPolicy] (the engine's own
 * alarms do not). Thread-safe: [onFacts] and the commands synchronise on one lock; the port is called outside it.
 */
class CarSurveyController(
    private val port: CarEnginePort,
    private val scope: CoroutineScope,
    private val alertPolicy: CarAlertPolicy = CarAlertPolicy(),
    private val lock: MotionLock = MotionLock(),
    restoreTimeoutMs: Long = RESTORE_TIMEOUT_MS,
) : CarSessionHub {
    private val _state = MutableStateFlow(CarSurveyState())
    override val state: StateFlow<CarSurveyState> = _state.asStateFlow()

    private val mutex = Any()
    private var phase = CarPhase.IDLE
    private var tracker = DriveTracker(paramsFor(port.settings.value))
    private var sessionId: Long? = null
    private var startingSession = false
    private var revisits = 0
    private var summary: DriveSummary? = null
    private var summarySessionId: Long? = null
    private var lastReadingMs: Long? = null
    private var startBlockOverride: CarStartBlock? = null
    private var sawRecording = false
    private var linkLostFlag = false
    private var gpsLostFlag = false
    private var driveStartedMs = 0L
    private var lastLevelFacts = CarEngineFacts()
    private var lastHotspot: RoadHotspot? = null

    init {
        scope.launch { port.facts.collect { onFacts(it) } }
        scope.launch {
            port.settings.collect { s ->
                synchronized(mutex) {
                    if (phase != CarPhase.DRIVING) tracker = DriveTracker(paramsFor(s))
                    publish(lastLevelFacts)
                }
            }
        }
        scope.launch { restore(restoreTimeoutMs) }
    }

    // ---- commands ----------------------------------------------------------------------------------

    override fun start(replaceRunningRecording: Boolean): CarStartResult {
        val f = port.facts.value
        val settings = port.settings.value
        val block = synchronized(mutex) {
            if (phase == CarPhase.DRIVING || startingSession) return CarStartResult.Started
            startBlockOverride = null
            blockFor(f, replaceRunningRecording).also { if (it == null) startingSession = true }
        }
        if (block != null) return CarStartResult.Blocked(block)
        scope.launch {
            val params = paramsFor(settings)
            if (f.recordingActive) port.stopRecording()
            val id = port.startDriveRecording(params).getOrNull()
            val spoken = synchronized(mutex) {
                startingSession = false
                if (id == null) {
                    startBlockOverride = CarStartBlock.RECORDING_FAILED
                    publish(lastLevelFacts)
                    return@synchronized false
                }
                startBlockOverride = null
                phase = CarPhase.DRIVING
                sessionId = id
                tracker = DriveTracker(params)
                revisits = 0
                summary = null
                lastHotspot = null
                lastReadingMs = null
                sawRecording = false
                linkLostFlag = false
                gpsLostFlag = false
                driveStartedMs = port.nowWallMs()
                alertPolicy.reset()
                publish(lastLevelFacts)
                true
            }
            if (spoken) cue(CarCue.DriveStarted)
        }
        return CarStartResult.Started
    }

    override fun stop() {
        val id: Long?
        synchronized(mutex) {
            if (phase != CarPhase.DRIVING) return
            id = sessionId
            finishLocked()
        }
        scope.launch {
            if (id != null) port.stopRecording()
            cue(CarCue.DriveStopped)
        }
    }

    override suspend fun markSpot(): MarkSpotResult {
        val pin: RevisitPin?
        val id: Long?
        synchronized(mutex) {
            if (phase != CarPhase.DRIVING) return MarkSpotResult.NotDriving
            pin = tracker.spot(port.nowWallMs())
            id = sessionId
        }
        if (pin == null) {
            cue(CarCue.SpotNotMarked)
            return MarkSpotResult.NoPosition
        }
        val pinId = port.savePin(id, pin)
        if (pinId == null) {
            cue(CarCue.SpotNotMarked)
            return MarkSpotResult.Failed
        }
        synchronized(mutex) {
            revisits++
            publish(lastLevelFacts)
        }
        cue(CarCue.SpotMarked)
        return MarkSpotResult.Saved(pinId)
    }

    override fun setMuted(muted: Boolean) {
        scope.launch { port.saveSettings(port.settings.value.copy(muted = muted)) }
        synchronized(mutex) { publish(lastLevelFacts, mutedOverride = muted) }
    }

    override fun setPassenger(passenger: Boolean) {
        scope.launch { port.saveSettings(port.settings.value.copy(passenger = passenger)) }
        synchronized(mutex) { publish(lastLevelFacts, passengerOverride = passenger) }
    }

    override fun dismissSummary() {
        synchronized(mutex) {
            if (phase != CarPhase.SUMMARY) return
            phase = CarPhase.IDLE
            summary = null
            summarySessionId = null
            startBlockOverride = null
            publish(lastLevelFacts)
        }
    }

    // ---- engine facts ------------------------------------------------------------------------------

    internal fun onFacts(f: CarEngineFacts) {
        val cues = ArrayList<CarCue>(2)
        var ended = false
        var endedId: Long? = null
        val persist = ArrayList<Triple<Long, String, Long>>()
        synchronized(mutex) {
            lastLevelFacts = f
            if (phase == CarPhase.DRIVING) {
                if (f.recordingActive) sawRecording = true
                // The engine stopped (detector turned off, survey ended elsewhere): the drive is over.
                if (sawRecording && (!f.recordingActive || !f.engineRunning)) {
                    endedId = sessionId
                    finishLocked()
                    ended = true
                    cues += CarCue.DriveStopped
                } else {
                    feed(f, cues, persist)
                    if (f.linkLost != linkLostFlag) {
                        linkLostFlag = f.linkLost
                        cues += if (f.linkLost) CarCue.LinkLost else CarCue.LinkBack
                    }
                    val gpsLost = f.gps != CarGpsStatus.OK || (f.fix?.let { f.readingWallMs != null && f.readingWallMs - it.wallMs > GPS_STALE_MS } ?: true)
                    if (gpsLost != gpsLostFlag) {
                        gpsLostFlag = gpsLost
                        if (gpsLost) cues += CarCue.GpsLost
                    }
                }
            }
            lock.onSpeed(port.nowWallMs(), speedFor(f))
            publish(f)
        }
        val sid = endedId
        if (ended) scope.launch { if (sid != null) port.stopRecording() }
        cues.forEach(::cue)
        if (persist.isNotEmpty()) scope.launch { persist.forEach { (id, payload, ms) -> port.logDriveEvent(id, "drive_hotspot", payload, ms) } }
    }

    private fun feed(f: CarEngineFacts, cues: MutableList<CarCue>, persist: MutableList<Triple<Long, String, Long>>) {
        val ms = f.readingWallMs ?: return
        if (ms == lastReadingMs) return
        lastReadingMs = ms
        if (f.readingStale) return
        val fix = f.fix?.takeIf { ms - it.wallMs in -1_000..GPS_STALE_MS }
        val sample = DriveSample(
            wallMs = ms,
            cps = f.cps,
            doseRateMicroSvH = f.doseRateMicroSvH,
            lat = fix?.lat,
            lon = fix?.lon,
            accuracyM = fix?.accuracyM,
            altitudeM = fix?.altitudeM,
            speedMps = fix?.speedMps,
        )
        for (e in tracker.onSample(sample)) {
            when (e) {
                is DriveEvent.HotspotStarted -> {
                    lastHotspot = e.hotspot
                    cues += CarCue.Hotspot(e.hotspot.peakDoseRateMicroSvH)
                }
                is DriveEvent.HotspotEnded -> {
                    lastHotspot = e.hotspot
                    sessionId?.let { persist += Triple(it, DrivePayloads.hotspot(e.hotspot), e.hotspot.endWallMs) }
                }
                is DriveEvent.TooFastChanged -> if (e.tooFast) cues += CarCue.TooFast
                is DriveEvent.BinClosed, is DriveEvent.Gap -> Unit
            }
        }
    }

    private fun finishLocked() {
        val events = tracker.flush()
        for (e in events) if (e is DriveEvent.HotspotEnded) lastHotspot = e.hotspot
        summary = tracker.summary(revisits)
        phase = CarPhase.SUMMARY
        summarySessionId = sessionId
        sessionId = null
        startBlockOverride = null
        publish(lastLevelFacts)
    }

    private suspend fun restore(timeoutMs: Long) {
        val id = port.openDriveSession() ?: return
        // Only resume when the engine really records this session again (someone reconnected the detector).
        val f = withTimeoutOrNull(timeoutMs) {
            port.facts.first { it.engineRunning && it.recordingActive && it.recordingSessionId == id }
        } ?: return
        val samples = port.loadDriveSamples(id)
        val count = port.revisitCount(id)
        synchronized(mutex) {
            if (phase != CarPhase.IDLE || startingSession) return
            val t = DriveTracker(paramsFor(port.settings.value))
            for (s in samples) t.onSample(s)
            tracker = t
            lastReadingMs = samples.lastOrNull()?.wallMs
            sessionId = id
            revisits = count
            phase = CarPhase.DRIVING
            sawRecording = true
            driveStartedMs = samples.firstOrNull()?.wallMs ?: port.nowWallMs()
            lastLevelFacts = f
            publish(f)
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private fun cue(c: CarCue) {
        val s = port.settings.value
        if (s.muted || !s.voiceCues) return
        if (alertPolicy.offer(c, port.nowWallMs())) port.speak(c)
    }

    private fun blockFor(f: CarEngineFacts, replace: Boolean): CarStartBlock? = when {
        !f.engineRunning -> CarStartBlock.NO_DETECTOR
        f.gps == CarGpsStatus.NO_PERMISSION -> CarStartBlock.NO_GPS_PERMISSION
        f.gps == CarGpsStatus.LOCATION_DISABLED -> CarStartBlock.LOCATION_OFF
        f.recordingActive && !replace -> CarStartBlock.WALK_RECORDING_RUNNING
        else -> null
    }

    private fun speedFor(f: CarEngineFacts): Double? =
        if (phase == CarPhase.DRIVING && tracker.lastFixWallMs != null) tracker.currentSpeedMps
        else f.fix?.speedMps?.toDouble()

    private fun publish(f: CarEngineFacts, mutedOverride: Boolean? = null, passengerOverride: Boolean? = null) {
        val settings = port.settings.value
        val passenger = passengerOverride ?: settings.passenger
        val speed = speedFor(f)
        val live = f.engineRunning && !f.readingStale && !f.linkLost && f.readingWallMs != null
        val duration = if (phase == CarPhase.DRIVING) (tracker.lastWallMs ?: driveStartedMs) - (tracker.firstWallMs ?: driveStartedMs) else 0L
        _state.value = CarSurveyState(
            phase = phase,
            startBlock = if (phase == CarPhase.DRIVING) null else blockFor(f, false) ?: startBlockOverride,
            level = f.alarmLevel,
            doseRateMicroSvH = if (live) f.smoothedDoseRateMicroSvH else null,
            speedKmh = speed?.let { (it * 3.6).toInt() },
            tooFast = phase == CarPhase.DRIVING && tracker.tooFast,
            linkLost = phase == CarPhase.DRIVING && linkLostFlag,
            gpsLost = phase == CarPhase.DRIVING && gpsLostFlag,
            distanceM = if (phase == CarPhase.DRIVING) tracker.distanceM else summary?.distanceM ?: 0.0,
            durationMs = if (phase == CarPhase.DRIVING) duration else summary?.durationMs ?: 0L,
            hotspotCount = if (phase == CarPhase.DRIVING) tracker.hotspots.size + (if (tracker.activeHotspot != null) 1 else 0) else summary?.hotspots?.size ?: 0,
            revisitCount = revisits,
            hotspotActive = phase == CarPhase.DRIVING && tracker.activeHotspot != null,
            lastHotspot = lastHotspot,
            muted = mutedOverride ?: settings.muted,
            passenger = passenger,
            locked = lock.locked(passenger),
            summary = summary,
            sessionId = if (phase == CarPhase.DRIVING) sessionId else summarySessionId,
        )
    }

    private companion object {
        const val GPS_STALE_MS = 10_000L
        const val RESTORE_TIMEOUT_MS = 20_000L

        fun paramsFor(s: CarSettings) = CarParams(binDistanceM = s.binDistanceM.toDouble(), tooFastKmh = s.tooFastKmh.toDouble())
    }
}
