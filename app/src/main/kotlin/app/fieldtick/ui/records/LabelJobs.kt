package app.fieldtick.ui.records

import app.fieldtick.data.storage.FileStore
import app.fieldtick.qr.label.LabelOutput
import app.fieldtick.sessions.model.LabelOutputKind
import app.fieldtick.sessions.model.LabelRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Turns a [LabelRequest] into files in the export cache and the [RecordsEffect] that hands them to the user (print
 * dialog, save-as, share sheet). Runs off the main thread; nothing leaves the phone until the user picks a target.
 */
internal object LabelJobs {
    const val PDF_NAME = "fieldtick-labels.pdf"
    const val PDF_MIME = "application/pdf"
    const val PNG_MIME = "image/png"

    suspend fun run(request: LabelRequest, files: FileStore, io: CoroutineDispatcher): RecordsEffect = withContext(io) {
        require(request.labels.isNotEmpty()) { "no labels" }
        when (request.output) {
            LabelOutputKind.SHARE_PNG -> {
                val written = ArrayList<File>()
                // One page in memory at a time: 100 roll labels at 300 dpi would be ~130 MB of bitmaps otherwise.
                LabelOutput.forEachPage(request.format, request.labels, request.includeNote, request.startCell) { i, bmp ->
                    val f = files.newExportFile("fieldtick-label-${i + 1}.png")
                    f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    written += f
                }
                if (written.size == 1) RecordsEffect.ShareFile(written.single(), PNG_MIME) else RecordsEffect.ShareFiles(written, PNG_MIME)
            }
            else -> {
                val file = files.newExportFile(PDF_NAME)
                val pages = file.outputStream().use { LabelOutput.writePdf(request.format, request.labels, request.includeNote, request.startCell, it) }
                when (request.output) {
                    LabelOutputKind.PRINT -> RecordsEffect.PrintFile(file, request.format, pages)
                    LabelOutputKind.SAVE_PDF -> RecordsEffect.SaveFile(file, PDF_MIME, PDF_NAME)
                    else -> RecordsEffect.ShareFile(file, PDF_MIME)
                }
            }
        }
    }
}
