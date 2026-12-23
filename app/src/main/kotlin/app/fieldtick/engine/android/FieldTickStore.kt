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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * [SurveyStore] over the process-wide `core:data` graph. The graph is obtained lazily through [data]
 * (off the main thread), so building the engine from UI code never opens the database on the main thread.
 */
class FieldTickStore(private val data: suspend () -> FieldTickData) : SurveyStore {
    constructor(data: FieldTickData) : this({ data })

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
    ): RecorderPort = Recorder(
        data().sessions.startSession(
            deviceSerial = serial, deviceModel = model, firmware = firmware, isPrivate = isPrivate,
            backgroundCps = backgroundCps, backgroundMicroSvH = backgroundMicroSvH, backgroundCapturedAt = backgroundCapturedAt,
        ),
    )

    override suspend fun createFind(find: Find): Long = data().finds.create(find)
    override suspend fun saveRock(rock: RockMeasurement): Long = data().rocks.save(rock)
    override suspend fun saveSpectrum(spectrum: SpectrumSnapshot): Long = data().spectra.save(spectrum)
    override suspend fun latestBackgroundSpectrum(serial: String): SpectrumSnapshot? = data().spectra.latestBackground(serial)

    private class Recorder(private val r: SessionRecorder) : RecorderPort {
        override val sessionId: Long get() = r.sessionId
        override val stats: StateFlow<SessionStats> get() = r.stats
        override fun append(sample: Sample, fix: GeoFix?) = r.append(sample, fix)
        override fun event(kind: String, level: AlarmLevel, payload: String, wallMs: Long) = r.event(kind, level, payload, wallMs)
        override fun setBackground(cps: Double?, microSvH: Double?, capturedAt: Long?) = r.setBackground(cps, microSvH, capturedAt)
        override suspend fun finish() = r.finish()
    }
}
