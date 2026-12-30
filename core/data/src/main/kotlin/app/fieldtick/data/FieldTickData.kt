package app.fieldtick.data

import android.content.Context
import android.util.Log
import app.fieldtick.data.backup.BackupManager
import app.fieldtick.data.backup.BackupSource
import app.fieldtick.data.backup.NoopBackupManager
import app.fieldtick.data.backup.PendingRestore
import app.fieldtick.data.backup.PendingRestoreStatus
import app.fieldtick.data.db.CustomMapLayerRepository
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.doselog.DoseLogRepository
import app.fieldtick.data.settings.SettingsDetectorConfigStore
import app.fieldtick.data.settings.SettingsRepository
import app.fieldtick.data.storage.FileStore
import app.fieldtick.detector.DetectorConfigStore
import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Process-wide data graph. Construct **once** (Application.onCreate or a DI singleton) via [get]:
 * the Room database and the DataStore must each have a single instance per process.
 *
 * Construction order matters: a staged backup restore is applied before the DB/DataStore open.
 * Then call [onAppStart] once from a background coroutine (closes sessions left open by a crash,
 * cleans transient files).
 */
class FieldTickData internal constructor(
    context: Context,
    /** Long-lived scope for recorders and DataStore; never cancelled in production. */
    val appScope: CoroutineScope,
    private val io: CoroutineDispatcher,
    database: FieldTickDatabase?,
    settingsFileName: String,
    nowWallMs: () -> Long,
) {
    private val appContext = context.applicationContext

    val files: FileStore = FileStore(appContext)

    /** True if this process start applied a restored backup. */
    val restoredOnStart: Boolean = database == null && PendingRestore.applyIfPresent(appContext, photosDir = files.photosDir, snapshotsDir = files.deviceSnapshotsDir, layersDir = files.mapLayersDir, voiceDir = files.voiceNotesDir)

    /**
     * A staged restore was **not** applied at this start because data newer than its staging was recorded
     * (e.g. a background cold start mid-survey); it stays pending until the user applies or discards it.
     */
    val restoreBlockedOnStart: Boolean = database == null && PendingRestore.status(appContext) == PendingRestoreStatus.BLOCKED

    val database: FieldTickDatabase = database ?: FieldTickDatabase.build(appContext, layersDir = files.mapLayersDir)

    val settings: SettingsRepository = SettingsRepository(
        SettingsRepository.createDataStore(appContext, appScope, settingsFileName),
        pendingImport = PendingRestore.settingsImportFile(appContext),
    )

    val detectorConfigs: DetectorConfigStore = SettingsDetectorConfigStore(settings)

    val sessions: SessionRepository = SessionRepository(this.database, files, appScope, io, RecorderConfig(), nowWallMs)
    val finds: FindRepository = FindRepository(this.database, files, io, nowWallMs)
    val voiceNotes: VoiceNoteRepository = VoiceNoteRepository(this.database, files, io, nowWallMs)
    /** Personal dose log (derived from the sessions; the station feature plugs its session ids in with [DoseLogRepository]'s constructor). */
    val doseLog: DoseLogRepository = DoseLogRepository(this.database, io, nowWallMs)
    val checkSources: CheckSourceRepository = CheckSourceRepository(this.database, io, nowWallMs)
    val rocks: RockRepository = RockRepository(this.database, io)
    val spectra: SpectrumRepository = SpectrumRepository(this.database, io)
    val sessionSpectra: SessionSpectraRepository = SessionSpectraRepository(this.database, io)
    val trips: TripRepository = TripRepository(this.database, sessions, io)
    val heatHistory: HeatHistoryRepository = HeatHistoryRepository(this.database, io)
    val coverage: CoverageRepository = CoverageRepository(this.database, io, nowWallMs)
    val outingArchives: OutingArchiveRepository = OutingArchiveRepository(this.database, io)
    val mapLayers: CustomMapLayerRepository = CustomMapLayerRepository(this.database, io, files.mapLayersDir)
    val backupSource: BackupSource = BackupSource(appContext, this.database, settings, files, io, nowWallMs)

    /** Remote backup transport; replace with the Drive implementation when available. */
    @Volatile var backupManager: BackupManager = NoopBackupManager()

    /** Start-up housekeeping. Safe to call more than once. Returns ids of recovered sessions. */
    suspend fun onAppStart(): List<Long> = withContext(Dispatchers.IO) {
        val recovered = runCatchingCancellable { sessions.recoverUnfinished() }
            .onFailure { Log.e(TAG, "Session recovery failed", it) }.getOrDefault(emptyList())
        // Off the critical path: a long recompute must not delay the caller; it is cancellable via appScope.
        appScope.launch(io) {
            try {
                SessionStatsMigration(sessions, settings).runIfNeeded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Stats recompute failed", e)
            }
        }
        runCatching { files.cleanupTransient() }
        runCatchingCancellable { finds.cleanupOrphanPhotos() }
        runCatchingCancellable { mapLayers.deleteOrphanFiles() }
        recovered
    }

    companion object {
        private const val TAG = "FieldTickData"
        @Volatile private var instance: FieldTickData? = null

        /** The process-wide instance (created on first call). */
        fun get(context: Context): FieldTickData = instance ?: synchronized(this) {
            instance ?: FieldTickData(
                context.applicationContext,
                CoroutineScope(SupervisorJob() + Dispatchers.IO),
                Dispatchers.IO,
                database = null,
                settingsFileName = SettingsRepository.FILE_NAME,
                nowWallMs = System::currentTimeMillis,
            ).also { instance = it }
        }
    }
}
