package app.fieldtick.car

import app.fieldtick.audio.speech.GuidanceSpeech
import app.fieldtick.data.FieldTickData
import app.fieldtick.data.db.EventKinds
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.prefs.UiPrefsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [CarEnginePort] over the survey engine and the database. Everything that starts a recording goes through the
 * engine's own commands, so a drive is an ordinary session (samples, track, alarms, backup) marked by a `drive` event.
 */
class AppCarEnginePort(
    state: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
    private val data: suspend () -> FieldTickData,
    private val uiPrefs: UiPrefsStore,
    private val speakGuidance: (GuidanceSpeech) -> Unit,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val recordingTimeoutMs: Long = 8_000,
) : CarEnginePort {
    private val engineState = state

    override val facts: StateFlow<CarEngineFacts> =
        state.map { it.toCarFacts() }.distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, state.value.toCarFacts())

    override val settings: StateFlow<CarSettings> =
        uiPrefs.prefs.map { it.toCarSettings() }.distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, CarSettings())

    override suspend fun saveSettings(settings: CarSettings) {
        runCatchingCancellable { uiPrefs.update { it.withCarSettings(settings) } }
    }

    override fun setMuted(muted: Boolean) = commands.setMuted(muted)

    override fun nowWallMs(): Long = clock()

    override suspend fun startDriveRecording(params: CarParams): Result<Long> = runCatchingCancellable {
        val before = engineState.value.recording.activeSessionId
        commands.startRecording()
        val id = withTimeoutOrNull(recordingTimeoutMs) {
            engineState.first { it.recording.active && it.recording.activeSessionId.let { id -> id != null && id != before } }
                .recording.activeSessionId
        } ?: error("recording did not start")
        data().sessions.addEvent(id, EventKinds.DRIVE, payload = DrivePayloads.driveStart(params), wallMs = clock())
        id
    }

    override suspend fun stopRecording() {
        if (!engineState.value.recording.active) return
        commands.stopRecording()
        withTimeoutOrNull(recordingTimeoutMs) { engineState.first { !it.recording.active } }
    }

    override suspend fun savePin(sessionId: Long?, pin: RevisitPin): Long? {
        sessionId ?: return null
        return runCatchingCancellable { data().sessions.addEvent(sessionId, EventKinds.REVISIT, payload = DrivePayloads.pin(pin), wallMs = pin.wallMs) }.getOrNull()
    }

    override suspend fun logDriveEvent(sessionId: Long, kind: String, payload: String, wallMs: Long) {
        runCatchingCancellable { data().sessions.addEvent(sessionId, kind, payload = payload, wallMs = wallMs) }
    }

    override suspend fun openDriveSession(): Long? =
        runCatchingCancellable { data().database.eventDao().sessionIdsWithKind(EventKinds.DRIVE).maxOrNull() }.getOrNull()

    override suspend fun loadDriveSamples(sessionId: Long): List<DriveSample> =
        runCatchingCancellable { data().sessions.samples(sessionId).map { it.toDriveSample() } }.getOrDefault(emptyList())

    override suspend fun revisitCount(sessionId: Long): Int =
        runCatchingCancellable { data().sessions.events(sessionId).count { it.kind == EventKinds.REVISIT } }.getOrDefault(0)

    override fun speak(cue: CarCue) {
        speakGuidance(GuidanceSpeech.Phrase { lang -> CarPhrases.text(cue, lang) })
    }
}

internal fun app.fieldtick.data.db.SamplePoint.toDriveSample() = DriveSample(
    wallMs = wallMs, cps = cps, doseRateMicroSvH = doseRateMicroSvH, lat = lat, lon = lon, accuracyM = accuracyM, altitudeM = altitudeM,
)
