package app.fieldtick.importer

import android.content.Context
import androidx.annotation.StringRes
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.data.db.CustomMapLayerRecord
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.ExistingUuids
import app.fieldtick.data.TripFindData
import app.fieldtick.data.TripImportOutcome
import app.fieldtick.data.TripSessionData
import app.fieldtick.data.TripSpectrumData
import app.fieldtick.model.AppSettings
import java.io.File

/**
 * Narrow data port consumed by the import handlers so `:feature:importer` stays decoupled from `:app`.
 * Production wires this to `AppGraph.data` and `AppGraph`; unit tests can provide real Room/DataStore
 * instances or lightweight fakes.
 */
interface ImportBackend {
    /** Validates and stages a backup ZIP for restore on next confirmed restart. NEVER auto-confirms or restarts. */
    suspend fun stageBackupRestore(zip: File): BackupManifest

    /** Saves a detector settings snapshot text file into app storage (`device-snapshots/`). */
    suspend fun saveDeviceSnapshotFile(fileName: String, content: String): File

    /** Hands off a detector settings JSON payload to the Detector screen restore-preview flow. */
    suspend fun openDetectorRestorePreview(json: String, sourceLabel: String)

    /** True when a detector with `SETTINGS_BACKUP` capability is currently connected. */
    fun isDetectorConnectedForRestore(): Boolean

    /** Returns an existing session id imported from a file with the same SHA-256 hash, or null. */
    suspend fun findImportedSessionByHash(sha256: String): Long?

    /** Inserts a completed imported session marked with `EventKinds.IMPORTED`. */
    suspend fun importSession(
        session: Session,
        samples: List<SamplePoint>,
        contentHash: String,
        sourceLabel: String,
        format: String,
    ): Long

    /** Returns an existing custom map layer imported from the same content hash, or null. */
    suspend fun findImportedMapLayerByHash(sha256: String): Long? = null

    /**
     * Persists a reusable custom map layer and returns its row id. The GPX bytes are copied from [source]
     * (streamed, never loaded into memory) into app storage; [layer] carries only metadata.
     */
    suspend fun importMapLayer(layer: CustomMapLayerRecord, source: File, allowDuplicate: Boolean = false, importAreas: Boolean = true): Long =
        throw UnsupportedOperationException("Custom map layers are not available")

    /** Persists a spectrum snapshot and returns its row id. */
    suspend fun saveSpectrum(snapshot: SpectrumSnapshot): Long

    /** The recorded sessions overlapping `[fromMs, toMs]` (an imported spectrogram joins the walk it was recorded with). */
    suspend fun sessionsOverlapping(fromMs: Long, toMs: Long): List<app.fieldtick.data.db.SessionTimesRow> = emptyList()

    /** How many spectrum slices [sessionId] already holds in `[fromMs, toMs]`. */
    suspend fun sessionSpectraInRange(sessionId: Long, fromMs: Long, toMs: Long): Int = 0

    /** Adds slices of the spectrum along a walk; returns how many were stored. */
    suspend fun addSessionSpectra(rows: List<app.fieldtick.data.db.SessionSpectrumRow>): Int = 0

    /** Marks spectrum [id] as the only background for its detector. */
    suspend fun setOnlyBackgroundSpectrum(id: Long): Boolean

    /** Current app settings (used for diff preview and privacy/EXIF defaults). */
    suspend fun currentSettings(): AppSettings

    /** Persists a settings transformation atomically. */
    suspend fun updateSettings(transform: (AppSettings) -> AppSettings): AppSettings

    /** Recent finds for the "Add photo to existing find" picker. */
    suspend fun listFinds(): List<FindChoice>

    /** Allocates a fresh photo file in `photos/`. */
    fun newPhotoFile(prefix: String, extension: String): File

    /** Allocates a fresh voice note file (`.m4a`) in `voice-notes/` (for the voice notes of a shared trip). */
    fun newVoiceNoteFile(): File = throw UnsupportedOperationException("Voice notes are not available")

    /** Attaches an existing photo file in `photos/` to find [findId]. */
    suspend fun addPhotoToFind(findId: Long, photo: File): Boolean

    /** Creates a new find (e.g., from an imported image's EXIF GPS) and returns its id. */
    suspend fun createFind(find: Find): Long

    /** Which of these shared-trip UUIDs the records already hold (default: none, for lightweight fakes). */
    suspend fun existingTripUuids(sessionUuids: Collection<String>, findUuids: Collection<String>, spectrumUuids: Collection<String>): ExistingUuids =
        ExistingUuids(emptySet(), emptySet(), emptySet())

    /** Merges a shared trip into the records in one transaction; rows whose UUID exists are skipped. */
    suspend fun importTrip(
        tripUuid: String,
        sessions: List<TripSessionData>,
        finds: List<TripFindData>,
        spectra: List<TripSpectrumData>,
    ): TripImportOutcome = throw UnsupportedOperationException("Shared trips are not available")

    /** Adds the saved areas of a shared trip (existing identical areas are skipped); returns how many were added. */
    suspend fun importSharedAreas(areas: List<Pair<String, app.fieldtick.model.coverage.GeoPolygon>>, label: String): Int = 0
}

/** Resolves localised, user-facing text for import results without tying handlers to a Context. */
fun interface ImportStrings {
    fun get(@StringRes id: Int, vararg args: Any): String
}

/**
 * Localised text from this port, or the English [fallback] when no port was supplied (pure-JVM
 * callers such as unit tests of the parsers).
 */
internal fun ImportStrings?.textOr(@StringRes id: Int, fallback: String, vararg args: Any): String =
    this?.get(id, *args) ?: fallback

/** Production [ImportStrings] backed by an Android [Context] (follows the app locale). */
class ContextImportStrings(private val context: Context) : ImportStrings {
    override fun get(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)
}
