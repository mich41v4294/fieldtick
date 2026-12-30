package app.fieldtick.engine.android

import app.fieldtick.data.FieldTickData
import app.fieldtick.data.SessionRecorder
import app.fieldtick.data.SessionStats
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.RockMeasurement
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.settings.DeviceBackground
import app.fieldtick.engine.RecorderPort
import app.fieldtick.engine.SurveyStore
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.GeoFix
import app.fieldtick.model.Sample
import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flow

/**
 * [SurveyStore] over the process-wide `core:data` graph. The graph is obtained lazily through [data]
 * (off the main thread), so building the engine from UI code never opens the database on the main thread.
 */
class FieldTickStore(
    private val data: suspend () -> FieldTickData,
    /** Barometer attached to every recorded sample (null: no pressure is recorded). */
    private val pressure: PressureSource? = null,
    /** True while this phone takes part in a group outing (new finds then default to the Group level). */
    private val inGroupOuting: suspend () -> Boolean = { false },
    /** Called with the uuid of a find that was deleted (undo): a find already sent to the group is withdrawn there. */
    private val findDeleted: (String) -> Unit = {},
) : SurveyStore {
    constructor(data: FieldTickData) : this({ data })

    /** Balanced start/stop of the barometer across overlapping recordings. */
    private val pressureLeases = pressure?.let(::PressureLeases)

    override val settings: Flow<AppSettings> = flow { emitAll(data().settings.settings) }

    override suspend fun loadBackground(serial: String): DeviceBackground? =
        data().settings.currentDevice().backgrounds[serial]

    override suspend fun saveBackground(serial: String, background: DeviceBackground) =
        data().settings.saveBackground(serial, background)

    override suspend fun clearBackground(serial: String) {
        data().settings.clearBackground(serial)
    }

    override suspend fun startRecording(
        serial: String,
        model: String,
        firmware: String,
        isPrivate: Boolean,
        backgroundCps: Double?,
        backgroundMicroSvH: Double?,
        backgroundCapturedAt: Long?,
        resumeWithinMs: Long,
        deviceDriver: String,
        deviceKey: String,
        firmwareBuild: String?,
    ): RecorderPort {
        val sessions = data().sessions
        val r = sessions.startSession(
            deviceSerial = serial, deviceModel = model, firmware = firmware, isPrivate = isPrivate,
            backgroundCps = backgroundCps, backgroundMicroSvH = backgroundMicroSvH, backgroundCapturedAt = backgroundCapturedAt,
            deviceDriver = deviceDriver, deviceKey = deviceKey, firmwareBuild = firmwareBuild,
            resumeWithinMs = resumeWithinMs,
        )
        val start = if (r.resumed) runCatchingCancellable { sessions.getSession(r.sessionId)?.startWallMs }.getOrNull() else null
        return Recorder(r, start, pressureLeases, pressureLeases?.acquire())
    }

    override suspend fun inGroupOuting(): Boolean = inGroupOuting.invoke()

    override suspend fun createFind(find: Find): Long = data().finds.create(find)
    override suspend fun getFind(id: Long): Find? = data().finds.get(id)
    override suspend fun deleteFind(id: Long): Boolean {
        val uuid = data().finds.get(id)?.uuid
        return data().finds.delete(id).also { if (it && uuid != null) findDeleted(uuid) }
    }
    override suspend fun saveRock(rock: RockMeasurement): Long = data().rocks.save(rock)
    override suspend fun updateRock(rock: RockMeasurement) = data().rocks.update(rock)
    override suspend fun saveSpectrum(spectrum: SpectrumSnapshot): Long = data().spectra.save(spectrum)
    override suspend fun saveSessionSpectrum(row: app.fieldtick.data.db.SessionSpectrumRow): Boolean = data().sessionSpectra.add(row) != null
    override suspend fun latestBackgroundSpectrum(deviceKey: String): SpectrumSnapshot? = data().spectra.latestBackground(deviceKey)

    // Room re-queries on every spectra write; only a change of the background set (id, detector, end time) emits.
    override val backgroundSpectraChanges: Flow<Any?> = flow { emitAll(data().spectra.observeList()) }
        .map { list -> list.filter { it.isBackground }.map { Triple(it.id, it.deviceKey, it.endWallMs) }.toSet() }
        .distinctUntilChanged()

    private class Recorder(
        private val r: SessionRecorder,
        override val startWallMs: Long?,
        private val pressure: PressureLeases?,
        /** Releases this recording's hold on the barometer (idempotent). */
        private val releasePressure: (() -> Unit)?,
    ) : RecorderPort {
        override val sessionId: Long get() = r.sessionId
        override val resumed: Boolean get() = r.resumed
        override val stats: StateFlow<SessionStats> get() = r.stats
        override fun append(sample: Sample, fix: GeoFix?) = r.append(sample, fix, pressure?.latestHpa())
        override fun event(kind: String, level: AlarmLevel, payload: String, wallMs: Long) = r.event(kind, level, payload, wallMs)
        override fun setBackground(cps: Double?, microSvH: Double?, capturedAt: Long?) = r.setBackground(cps, microSvH, capturedAt)
        override suspend fun finish() {
            try {
                r.finish()
            } finally {
                releasePressure?.invoke()
            }
        }
    }
}
