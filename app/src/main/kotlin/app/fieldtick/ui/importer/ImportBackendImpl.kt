package app.fieldtick.ui.importer

import app.fieldtick.AppGraph
import app.fieldtick.data.ExistingUuids
import app.fieldtick.data.TripFindData
import app.fieldtick.data.TripImportOutcome
import app.fieldtick.data.TripSessionData
import app.fieldtick.data.TripSpectrumData
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.data.db.CustomMapLayerRecord
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.detector.Capability
import app.fieldtick.importer.FindChoice
import app.fieldtick.importer.ImportBackend
import app.fieldtick.model.AppSettings
import kotlinx.coroutines.flow.first
import java.io.File

/** Production [ImportBackend] wired to [AppGraph] and `core:data` repositories. */
class AppImportBackend(
    private val graph: AppGraph,
) : ImportBackend {

    override suspend fun stageBackupRestore(zip: File): BackupManifest =
        graph.dataAsync().backupSource.stageRestore(zip)

    override suspend fun saveDeviceSnapshotFile(fileName: String, content: String): File =
        graph.dataAsync().files.saveDeviceSnapshot(fileName, content)

    override suspend fun openDetectorRestorePreview(json: String, sourceLabel: String) {
        graph.pendingDetectorSettings.value = json to sourceLabel
    }

    override fun isDetectorConnectedForRestore(): Boolean {
        val s = graph.state.value
        return s.isRunning && s.device?.has(Capability.SETTINGS_BACKUP) == true
    }

    override suspend fun findImportedSessionByHash(sha256: String): Long? =
        graph.dataAsync().sessions.findImportedSessionByHash(sha256)

    override suspend fun importSession(
        session: Session,
        samples: List<SamplePoint>,
        contentHash: String,
        sourceLabel: String,
        format: String,
    ): Long = graph.dataAsync().sessions.importSession(
        session = session,
        samples = samples,
        contentHash = contentHash,
        sourceLabel = sourceLabel,
        format = format,
    )

    override suspend fun findImportedMapLayerByHash(sha256: String): Long? =
        graph.dataAsync().mapLayers.findIdByHash(sha256)

    override suspend fun importMapLayer(layer: CustomMapLayerRecord, source: File, allowDuplicate: Boolean, importAreas: Boolean): Long =
        graph.dataAsync().mapLayers.import(layer, source, allowDuplicate, importAreas)

    override suspend fun saveSpectrum(snapshot: SpectrumSnapshot): Long =
        graph.dataAsync().spectra.save(snapshot)

    override suspend fun sessionsOverlapping(fromMs: Long, toMs: Long) =
        graph.dataAsync().sessionSpectra.sessionsOverlapping(fromMs, toMs)

    override suspend fun sessionSpectraInRange(sessionId: Long, fromMs: Long, toMs: Long) =
        graph.dataAsync().sessionSpectra.countInRange(sessionId, fromMs, toMs)

    override suspend fun addSessionSpectra(rows: List<app.fieldtick.data.db.SessionSpectrumRow>) =
        graph.dataAsync().sessionSpectra.addAll(rows)

    override suspend fun setOnlyBackgroundSpectrum(id: Long): Boolean =
        graph.dataAsync().spectra.setOnlyBackground(id)

    override suspend fun currentSettings(): AppSettings =
        graph.dataAsync().settings.current()

    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings): AppSettings =
        graph.dataAsync().settings.update(transform)

    override suspend fun listFinds(): List<FindChoice> =
        graph.dataAsync().finds.observeFinds().first().take(50).map { fwr ->
            val f = fwr.find
            FindChoice(id = f.id, name = f.name, wallMs = f.wallMs, lat = f.lat, lon = f.lon)
        }

    override fun newPhotoFile(prefix: String, extension: String): File =
        graph.data.files.newPhotoFile(prefix = prefix, extension = extension)

    override fun newVoiceNoteFile(): File = graph.data.files.newVoiceNoteFile()

    override suspend fun addPhotoToFind(findId: Long, photo: File): Boolean =
        graph.dataAsync().finds.addPhoto(findId, photo)

    override suspend fun createFind(find: Find): Long =
        graph.dataAsync().finds.create(find)

    override suspend fun existingTripUuids(
        sessionUuids: Collection<String>,
        findUuids: Collection<String>,
        spectrumUuids: Collection<String>,
    ): ExistingUuids = graph.dataAsync().trips.existing(sessionUuids, findUuids, spectrumUuids)

    override suspend fun importTrip(
        tripUuid: String,
        sessions: List<TripSessionData>,
        finds: List<TripFindData>,
        spectra: List<TripSpectrumData>,
    ): TripImportOutcome = graph.dataAsync().trips.import(tripUuid, sessions, finds, spectra)

    override suspend fun importSharedAreas(areas: List<Pair<String, app.fieldtick.model.coverage.GeoPolygon>>, label: String): Int =
        graph.dataAsync().coverage.importSharedAreas(areas, label)
}
