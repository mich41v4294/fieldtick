package app.fieldtick.importer

import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.data.settings.SettingsDiffEntry
import app.fieldtick.detector.CustomDetectorConfig
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.model.CustomMapLayer
import java.io.File

/** Confidence returned by an [ImportHandler] during content-based detection. */
enum class ImportConfidence(val rank: Int) {
    NONE(0),
    LOW(1),
    MEDIUM(2),
    HIGH(3),
    EXACT(4),
}

/** High-level classification of an importable file. */
enum class ImportKind {
    BACKUP_ZIP,
    DETECTOR_SETTINGS,
    TRACK,
    GPX,
    SPECTRUM,
    IMAGE,
    APP_SETTINGS,
    DETECTOR_CONFIG,
    /** A shared trip file (`*.fieldtick`): sessions, finds, optional photos and spectra from a friend. */
    TRIP,
    UNKNOWN,
}

/** A file safely copied into the app cache with computed metadata and SHA-256 hash. */
data class StagedImportFile(
    val id: String,
    val file: File,
    val displayName: String,
    val declaredMime: String?,
    val sizeBytes: Long,
    val sha256: String,
    val sourceUri: String = "",
)

/** What to do with a `fieldtick.detector-settings` file. */
enum class DetectorSettingsAction {
    /** Hand off to the Detector screen restore-preview flow (never writes directly). */
    OPEN_PREVIEW,
    /** Save the snapshot file in app storage for later review/restore. */
    SAVE_SNAPSHOT,
}

/** What to do with a shared trip file. */
enum class TripImportMode {
    /** Copy the sessions, finds, photos and spectra into the user's records (marked "From …"). */
    MERGE,
    /** Keep nothing in the records: add the trip only as a toggleable layer on the map. */
    LAYER_ONLY,
}

/** User-selectable import options passed to [ImportHandler.import]. */
data class ImportOptions(
    val detectorSettingsAction: DetectorSettingsAction = DetectorSettingsAction.OPEN_PREVIEW,
    val allowDuplicateTrack: Boolean = false,
    val allowDuplicateMapLayer: Boolean = false,
    /** GPX: show closed rings (polygons) as areas. Off skips them entirely (smaller, faster layer). */
    val importMapAreas: Boolean = true,
    val importSpectrumBackground: Boolean = true,
    /** Mark a single imported spectrum as background for its detector. */
    val markSpectrumAsBackground: Boolean = false,
    /** Target find id for image imports; null creates a new find. */
    val targetFindId: Long? = null,
    val newFindName: String = "",
    val stripImageExif: Boolean = true,
    val selectedAppSettingsSections: Set<String> = APP_SETTINGS_SECTIONS,
    val tripMode: TripImportMode = TripImportMode.MERGE,
    /** Copy the photos of a shared trip (only used with [TripImportMode.MERGE]). */
    val tripIncludePhotos: Boolean = true,
    /** Copy the voice notes of a shared trip (only used with [TripImportMode.MERGE]). */
    val tripIncludeVoiceNotes: Boolean = true,
    /** Add the saved survey areas a shared trip carries (only used with [TripImportMode.MERGE]). */
    val tripIncludeAreas: Boolean = true,
) {
    companion object {
        val APP_SETTINGS_SECTIONS: Set<String> = setOf("alarm", "audio", "display", "watch", "map", "sharing")
    }
}

/** Post-import destination for "Open" actions in the result card. */
sealed interface OpenTarget {
    data object BackupSettings : OpenTarget
    data class DetectorPreview(val json: String, val sourceLabel: String) : OpenTarget
    data class Session(val sessionId: Long) : OpenTarget
    data object Map : OpenTarget
    data class Spectrum(val snapshotId: Long) : OpenTarget
    data object SpectrumList : OpenTarget
    data class Find(val findId: Long) : OpenTarget
    data object Settings : OpenTarget
    data object DetectorScreen : OpenTarget
}

/** Existing find summary shown in the image import picker. */
data class FindChoice(
    val id: Long,
    val name: String,
    val wallMs: Long,
    val lat: Double?,
    val lon: Double?,
)

/** Preview data produced by each [ImportHandler] before the user confirms import. */
sealed interface ImportPreview {
    val kind: ImportKind
    val title: String
    val fileName: String
    val sizeBytes: Long
    val warning: String? get() = null

    data class Backup(
        override val title: String,
        override val fileName: String,
        override val sizeBytes: Long,
        val manifest: BackupManifest,
        override val warning: String? = null,
    ) : ImportPreview {
        override val kind: ImportKind = ImportKind.BACKUP_ZIP
    }

    data class DetectorSettings(
        override val title: String,
        override val fileName: String,
        override val sizeBytes: Long,
        val snapshot: DeviceSettingsSnapshot,
        val groupCounts: Map<String, Int>,
        val hasCalibration: Boolean,
        val isAnonymous: Boolean,
        val detectorConnected: Boolean,
        override val warning: String? = null,
    ) : ImportPreview {
        override val kind: ImportKind = ImportKind.DETECTOR_SETTINGS
    }

    data class Track(
        override val title: String,
        override val fileName: String,
        override val sizeBytes: Long,
        val formatLabel: String,
        val trackName: String,
        val deviceModel: String?,
        val deviceSerial: String?,
        val pointCount: Int,
        val skippedRows: Int,
        val startWallMs: Long?,
        val endWallMs: Long?,
        val maxDoseRateMicroSvH: Double,
        val duplicateSessionId: Long?,
        override val warning: String? = null,
    ) : ImportPreview {
        override val kind: ImportKind = ImportKind.TRACK
    }

    data class Gpx(
        override val title: String,
        override val fileName: String,
        override val sizeBytes: Long,
        /**
         * Lightweight preview copy of the parsed layer: metadata, styles and extension facts only.
         * Point geometry is deliberately NOT retained here — a large export must not keep hundreds
         * of thousands of points in hub UI state while the card is displayed. Use the explicit
         * count fields below for what the card shows.
         */
        val layer: CustomMapLayer,
        val pointCount: Int,
        /** Waypoints alone; [pointCount] is every point of the file (routes, tracks and areas included). */
        val waypointCount: Int = 0,
        val segmentCount: Int = 0,
        val routeCount: Int = 0,
        val trackCount: Int = 0,
        val areaCount: Int = 0,
        /** Plain line segments (not closed rings) and closed rings detected as polygons; see `GpxAreas`. */
        val lineSegmentCount: Int = 0,
        val polygonCount: Int = 0,
        val duplicateLayerId: Long?,
        val errors: List<String> = emptyList(),
        /** True total of skipped invalid items, including ones beyond the retained [errors] window. */
        val errorCount: Int = errors.size,
        override val warning: String? = null,
        /** The file carries OsmAnd extension elements (shown as a caption only then). */
        val hasOsmAndExtensions: Boolean = false,
    ) : ImportPreview {
        override val kind: ImportKind = ImportKind.GPX

        /** The file holds only closed outlines (areas) and the options skip them: nothing would be imported. */
        fun nothingLeft(importAreas: Boolean): Boolean = !importAreas && polygonCount > 0 && lineSegmentCount == 0 && waypointCount == 0
    }

    data class Spectrum(
        override val title: String,
        override val fileName: String,
        override val sizeBytes: Long,
        val formatLabel: String,
        val spectrumName: String,
        val spectrumCount: Int,
        val channels: Int,
        val totalCounts: Long,
        val realTimeS: Double,
        val liveTimeS: Double?,
        val model: String?,
        val serial: String?,
        val energyMinKeV: Double?,
        val energyMaxKeV: Double?,
        val hasBackground: Boolean,
        val backgroundOnly: Boolean,
        override val warning: String? = null,
    ) : ImportPreview {
        override val kind: ImportKind = ImportKind.SPECTRUM
    }

    data class Image(
        override val title: String,
        override val fileName: String,
        override val sizeBytes: Long,
        val widthPx: Int,
        val heightPx: Int,
        val mimeType: String,
        val exifLat: Double?,
        val exifLon: Double?,
        val exifTakenWallMs: Long?,
        val stripExifDefault: Boolean,
        val existingFinds: List<FindChoice>,
        override val warning: String? = null,
    ) : ImportPreview {
        override val kind: ImportKind = ImportKind.IMAGE
    }

    data class AppSettings(
        override val title: String,
        override val fileName: String,
        override val sizeBytes: Long,
        val schemaVersion: Int,
        val createdAtWallMs: Long,
        val appVersion: String,
        val diffs: List<SettingsDiffEntry>,
        val sectionsPresent: Set<String>,
        val ignoredKeys: List<String>,
        override val warning: String? = null,
    ) : ImportPreview {
        override val kind: ImportKind = ImportKind.APP_SETTINGS
    }

    /** Preview of a shared trip file. Counts are what the file holds; the `new…` counts exclude what is already imported. */
    data class Trip(
        override val title: String,
        override val fileName: String,
        override val sizeBytes: Long,
        val tripTitle: String,
        val author: String,
        val createdAtMs: Long,
        val appVersion: String,
        val sessionCount: Int,
        val findCount: Int,
        val photoCount: Int,
        val spectrumCount: Int,
        val newSessionCount: Int,
        val newFindCount: Int,
        val startMs: Long?,
        val endMs: Long?,
        /** 0 = exact positions, otherwise rounded to a grid of this many metres. */
        val roundedToM: Int,
        override val warning: String? = null,
        val voiceNoteCount: Int = 0,
        /** Saved survey areas in the file (0 for files without the optional section). */
        val areaCount: Int = 0,
    ) : ImportPreview {
        override val kind: ImportKind = ImportKind.TRIP
    }

    data class DetectorConfig(
        override val title: String,
        override val fileName: String,
        override val sizeBytes: Long,
        val config: CustomDetectorConfig,
        val pluginRegistered: Boolean,
        val validation: DetectorConfigValidation,
        val configKeyCount: Int,
        override val warning: String? = null,
    ) : ImportPreview {
        override val kind: ImportKind = ImportKind.DETECTOR_CONFIG
    }
}

/** Outcome of importing one staged item. */
sealed interface ImportResult {
    data class Success(
        val kind: ImportKind,
        val title: String,
        val message: String,
        val openTarget: OpenTarget? = null,
        val requiresRestartConfirm: Boolean = false,
    ) : ImportResult

    data class Failure(
        val kind: ImportKind,
        val reason: String,
        val securityViolation: Boolean = false,
    ) : ImportResult
}

/** Extensible handler contract for a single import format. */
interface ImportHandler {
    val id: String
    val kind: ImportKind

    /** Content-based detection confidence. Implementations must ignore filename/MIME as sole proof. */
    suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence

    /** Builds a preview summary (must not mutate app data). */
    suspend fun preview(file: StagedImportFile): ImportPreview

    /** Performs the import with user-chosen [options]. */
    suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult
}

/** Error codes for localized, actionable error reporting in the Import Hub UI. */
enum class ImportErrorCode {
    TOO_LARGE,
    UNSAFE_ZIP_PATH,
    ZIP_BOMB,
    XML_ENTITY_FORBIDDEN,
    UNSUPPORTED_FORMAT,
    CORRUPT_FILE,
    READ_FAILED,
    OUT_OF_MEMORY,
    NO_PLUGIN,
    DUPLICATE,
}

/** Security or format error thrown during ingestion/sniffing/preview. */
class ImportException(
    val code: ImportErrorCode,
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
