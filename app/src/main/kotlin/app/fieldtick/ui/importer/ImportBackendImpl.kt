package app.fieldtick.ui.importer

import app.fieldtick.AppGraph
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
        graph.dataAsync().mapLayers.findByHash(sha256)?.id

    override suspend fun importMapLayer(layer: CustomMapLayerRecord, allowDuplicate: Boolean): Long =
        graph.dataAsync().mapLayers.import(layer, allowDuplicate)

    override suspend fun saveSpectrum(snapshot: SpectrumSnapshot): Long =
        graph.dataAsync().spectra.save(snapshot)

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

    override suspend fun addPhotoToFind(findId: Long, photo: File): Boolean =
        graph.dataAsync().finds.addPhoto(findId, photo)

    override suspend fun createFind(find: Find): Long =
        graph.dataAsync().finds.create(find)
}
