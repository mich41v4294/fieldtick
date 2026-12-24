package app.fieldtick.ui.detectoradd

import android.net.Uri
import app.fieldtick.FieldTickApp
import app.fieldtick.ui.diagnostics.AppDiagnosticsFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DetectorGuideSharedReport(
    val uri: Uri,
    val fileName: String,
    val sizeBytes: Long,
)

interface DetectorGuideReportStore {
    suspend fun create(report: DetectorGuideReport): DetectorGuideSharedReport
}

/** Writes into FileStore's transient export directory and exposes a read-only FileProvider URI. */
class AppDetectorGuideReportStore(private val app: FieldTickApp) : DetectorGuideReportStore {
    private val diagnostics by lazy { AppDiagnosticsFiles(app) }

    override suspend fun create(report: DetectorGuideReport): DetectorGuideSharedReport = withContext(Dispatchers.IO) {
        val data = app.graph.dataAsync()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(report.createdAtWallMs))
        val file = data.files.newExportFile("fieldtick-detector-guide-$stamp.zip")
        DetectorGuideReportWriter.write(file, report, diagnostics.redactor())
        DetectorGuideSharedReport(data.files.uriFor(file), file.name, file.length())
    }
}
