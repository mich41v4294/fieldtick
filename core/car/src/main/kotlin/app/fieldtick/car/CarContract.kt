package app.fieldtick.car

import app.fieldtick.model.AlarmLevel
import kotlinx.coroutines.flow.StateFlow

/** Why [CarCommands.start] is refused right now. */
enum class CarStartBlock {
    /** No connected detector (the engine's survey is not running). Car mode never connects one itself. */
    NO_DETECTOR,
    NO_GPS_PERMISSION,
    LOCATION_OFF,
    /** A normal (walk) recording is running; confirm with `start(replaceRunningRecording = true)` on the phone. */
    WALK_RECORDING_RUNNING,
    /** The recording could not be started (storage trouble); try again. */
    RECORDING_FAILED,
}

sealed interface CarStartResult {
    data object Started : CarStartResult
    data class Blocked(val reason: CarStartBlock) : CarStartResult
}

sealed interface MarkSpotResult {
    data class Saved(val pinId: Long) : MarkSpotResult
    /** No fresh position: nothing saved. */
    data object NoPosition : MarkSpotResult
    /** The pin could not be stored. */
    data object Failed : MarkSpotResult
    data object NotDriving : MarkSpotResult
}

enum class CarPhase { IDLE, DRIVING, SUMMARY }

/**
 * Everything a car front-end shows, as one immutable snapshot (docs/design/CAR_MODE.md). Formatting of the dose value
 * (unit, decimals) is the front-end's job and follows the app's dose unit setting.
 */
data class CarSurveyState(
    val phase: CarPhase = CarPhase.IDLE,
    /** Why start would be refused now (IDLE and SUMMARY); null = can start. */
    val startBlock: CarStartBlock? = CarStartBlock.NO_DETECTOR,
    /** The engine's alarm level (colour of the big value). */
    val level: AlarmLevel = AlarmLevel.NONE,
    /** Smoothed dose rate, µSv/h; null = no live reading (never the last value presented as live). */
    val doseRateMicroSvH: Double? = null,
    val speedKmh: Int? = null,
    val tooFast: Boolean = false,
    val linkLost: Boolean = false,
    val gpsLost: Boolean = false,
    val distanceM: Double = 0.0,
    val durationMs: Long = 0,
    val hotspotCount: Int = 0,
    val revisitCount: Int = 0,
    val hotspotActive: Boolean = false,
    val lastHotspot: RoadHotspot? = null,
    val muted: Boolean = false,
    val passenger: Boolean = false,
    /** Motion lock active (moving and not passenger): offer only the essentials. */
    val locked: Boolean = false,
    val summary: DriveSummary? = null,
    /** The drive's session (while driving and in the summary): what the exports read. */
    val sessionId: Long? = null,
) {
    val isDriving: Boolean get() = phase == CarPhase.DRIVING
}

/** Commands of the car session. Safe to call from any thread. */
interface CarCommands {
    /**
     * Starts a drive recording. Blocked with the reason when it cannot start. A running walk recording is never
     * silently converted: [replaceRunningRecording] stops it first and is only passed after the user confirmed.
     */
    fun start(replaceRunningRecording: Boolean = false): CarStartResult

    /** Ends the drive (also while locked) and shows the summary. */
    fun stop()

    /** Saves a "to revisit" pin at the lag-corrected position. Always allowed while driving, at any speed. */
    suspend fun markSpot(): MarkSpotResult

    /** Silences the car cues (never the engine's alarms). */
    fun setMuted(muted: Boolean)
    fun setPassenger(passenger: Boolean)
    fun dismissSummary()
}

/** The one live car session, `AppGraph.carSession`. Front-ends (phone car screen, Android Auto) only use this. */
interface CarSessionHub : CarCommands {
    val state: StateFlow<CarSurveyState>
}

// ---- what the host (app) provides ------------------------------------------------------------------

enum class CarGpsStatus { OK, WAITING_FOR_FIX, NO_PERMISSION, LOCATION_DISABLED, OFF }

data class CarFix(
    val wallMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float?,
    val altitudeM: Double?,
    val speedMps: Float?,
)

/** The engine's state reduced to what the car core needs. The host emits a new value about once a second. */
data class CarEngineFacts(
    /** The detector survey is running (a detector is connected or reconnecting). */
    val engineRunning: Boolean = false,
    /** The detector link is down right now (reconnecting / no data). */
    val linkLost: Boolean = false,
    /** Wall time of the latest reading; null before the first one. A new value = a new sample. */
    val readingWallMs: Long? = null,
    val cps: Double = 0.0,
    val doseRateMicroSvH: Double = 0.0,
    val smoothedDoseRateMicroSvH: Double = 0.0,
    val readingStale: Boolean = false,
    val alarmLevel: AlarmLevel = AlarmLevel.NONE,
    val fix: CarFix? = null,
    val gps: CarGpsStatus = CarGpsStatus.OFF,
    val recordingActive: Boolean = false,
    val recordingSessionId: Long? = null,
    /** The user's all-silencing mute (the same switch as the phone's Live screen, notification and watch); not persisted. */
    val muted: Boolean = false,
)

/** User settings of car mode (persisted by the host). */
data class CarSettings(
    val binDistanceM: Int = 25,
    val tooFastKmh: Int = 50,
    val voiceCues: Boolean = true,
    val suggestEnter: Boolean = true,
    val passenger: Boolean = false,
)

/** What the car core needs from the app. Implemented over `SurveyEngine`/`SurveyState` and the database in `:app`. */
interface CarEnginePort {
    val facts: StateFlow<CarEngineFacts>
    val settings: StateFlow<CarSettings>
    suspend fun saveSettings(settings: CarSettings)

    /** Sets the app-wide mute (ticks, speech, alarm sounds and haptics, phone and watch): the one the phone UI uses. */
    fun setMuted(muted: Boolean)
    fun nowWallMs(): Long

    /**
     * Starts recording a new drive session and writes the `drive` session event (marks it as a drive for the
     * coverage corridor and the exports). Returns the session id.
     */
    suspend fun startDriveRecording(params: CarParams): Result<Long>

    /** Stops the running recording (a drive, or a walk the user agreed to replace). */
    suspend fun stopRecording()

    /** Stores the pin (outside `finds`); returns its id or null when it could not be saved. */
    suspend fun savePin(sessionId: Long?, pin: RevisitPin): Long?

    /** Appends a `drive_*` event to the session (hotspots): small JSON payload. Best effort. */
    suspend fun logDriveEvent(sessionId: Long, kind: String, payload: String, wallMs: Long)

    /** The active drive session left from before a process restart, or null. */
    suspend fun openDriveSession(): Long?
    suspend fun loadDriveSamples(sessionId: Long): List<DriveSample>
    suspend fun revisitCount(sessionId: Long): Int

    /** Speaks a cue that the policy let through (REQUESTED priority; never over an alarm). */
    fun speak(cue: CarCue)
}
