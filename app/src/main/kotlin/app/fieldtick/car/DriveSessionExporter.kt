package app.fieldtick.car

import app.fieldtick.data.FieldTickData
import app.fieldtick.data.db.EventKinds
import app.fieldtick.export.ExportFormat
import java.io.File
import java.time.ZoneId

enum class CarExportFormat(val extension: String, val mime: String) {
    GPX("gpx", "application/gpx+xml"),
    KML("kml", "application/vnd.google-earth.kml+xml"),
    CSV("csv", "text/csv"),
    /** Safecast bGeigie log (`$BNRDD`). Nothing is uploaded: the file is shared by the user. */
    SAFECAST("log", "text/plain"),
}

/** A finished drive as stored: samples, hotspots and revisit pins, rebuilt from the session (restart-proof). */
class StoredDrive(
    val sessionId: Long,
    val startWallMs: Long,
    val samples: List<DriveSample>,
    val hotspots: List<RoadHotspot>,
    val pins: List<RevisitPin>,
    val deviceModel: String?,
)

/** Builds the export files of a drive session (docs/design/CAR_MODE.md, "Export and coverage"). */
class DriveSessionExporter(
    private val data: suspend () -> FieldTickData,
    private val labels: () -> DriveExportLabels,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {
    suspend fun load(sessionId: Long): StoredDrive? {
        val d = data()
        val session = d.sessions.getSession(sessionId) ?: return null
        val samples = d.sessions.samples(sessionId).map { it.toDriveSample() }
        val events = d.sessions.events(sessionId)
        val pins = events.filter { it.kind == EventKinds.REVISIT }.mapNotNull { DrivePayloads.parsePin(it.wallMs, it.payload) }
        val stored = events.filter { it.kind == EventKinds.DRIVE_HOTSPOT }.mapNotNull { DrivePayloads.parseHotspot(it.payload) }
        // Hotspots are stored when they end; a drive cut short (crash, detector off) is re-analysed from its samples.
        val hotspots = stored.ifEmpty { DriveAnalyzer.analyze(samples).hotspots }
        return StoredDrive(sessionId, session.startWallMs, samples, hotspots, pins, session.deviceModel.takeIf { it.isNotBlank() })
    }

    /** Writes the file into the transient export folder and returns it. */
    suspend fun export(sessionId: Long, format: CarExportFormat): File? {
        val drive = load(sessionId) ?: return null
        val d = data()
        val stamp = ExportFormat.pattern(drive.startWallMs, "yyyy-MM-dd HHmm", zone())
        val name = "FieldTick drive $stamp"
        val text = when (format) {
            CarExportFormat.GPX -> DriveExport.gpx(name, drive.samples, drive.hotspots, drive.pins, labels())
            CarExportFormat.KML -> DriveExport.kml(name, drive.samples, drive.hotspots, drive.pins, labels())
            CarExportFormat.CSV -> DriveExport.samplesCsv(drive.samples)
            CarExportFormat.SAFECAST -> DriveExport.safecastLog(drive.samples)
        }
        val file = d.files.newExportFile("$name.${format.extension}")
        file.writeText(text, Charsets.UTF_8)
        return file
    }
}
