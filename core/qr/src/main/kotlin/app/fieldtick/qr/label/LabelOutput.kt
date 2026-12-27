package app.fieldtick.qr.label

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.roundToInt

/** Renders a batch of labels to a multi-page PDF, to PNG pages, or to the Android print framework. */
object LabelOutput {
    /** Writes [labels] as a PDF with the pages [LabelLayout.paginate] gives; returns the page count. */
    fun writePdf(format: LabelFormat, labels: List<LabelContent>, includeNote: Boolean, startCell: Int, out: OutputStream): Int {
        val pages = LabelLayout.paginate(format, labels.size, startCell)
        val doc = PdfDocument()
        try {
            for (page in pages) {
                val info = PdfDocument.PageInfo.Builder(format.pageWidthPt, format.pageHeightPt, page.number).create()
                val p = doc.startPage(info)
                drawPage(p.canvas, page, labels, includeNote)
                doc.finishPage(p)
            }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
        return pages.size
    }

    /**
     * Renders the pages one at a time at [dpi] (single-label stock: one per label; a sheet: one per sheet), handing each
     * to [consume] and recycling it afterwards, so a batch of hundreds of labels never holds more than one bitmap.
     * Returns the page count.
     */
    fun forEachPage(
        format: LabelFormat,
        labels: List<LabelContent>,
        includeNote: Boolean,
        startCell: Int,
        dpi: Int = defaultDpi(format),
        consume: (index: Int, page: Bitmap) -> Unit,
    ): Int {
        val pages = LabelLayout.paginate(format, labels.size, startCell)
        pages.forEachIndexed { i, page ->
            val bmp = renderPage(page, labels, includeNote, dpi)
            try {
                consume(i, bmp)
            } finally {
                bmp.recycle()
            }
        }
        return pages.size
    }

    /** A white bitmap of [page] at [dpi]. */
    fun renderPage(page: LabelPage, labels: List<LabelContent>, includeNote: Boolean, dpi: Int): Bitmap {
        val f = page.format
        val w = (f.pageWidthMm / 25.4 * dpi).roundToInt().coerceAtLeast(1)
        val h = (f.pageHeightMm / 25.4 * dpi).roundToInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        canvas.scale(dpi / 72f, dpi / 72f)
        drawPage(canvas, page, labels, includeNote)
        return bmp
    }

    fun defaultDpi(format: LabelFormat): Int = if (format.isSheet) 200 else 300

    private fun drawPage(canvas: Canvas, page: LabelPage, labels: List<LabelContent>, includeNote: Boolean) {
        for (cell in page.cells) LabelPainter.draw(canvas, cell.rect, labels[cell.itemIndex], includeNote)
        drawGuides(canvas, page.format)
    }

    /** Thin dashed cut guides of a tiled sheet: on the tile edges and in the margin beyond the grid, never over a label. */
    private fun drawGuides(canvas: Canvas, format: LabelFormat) {
        val guides = LabelLayout.cutGuides(format)
        if (guides.isEmpty()) return
        val paint = android.graphics.Paint().apply {
            color = Color.BLACK; strokeWidth = 0.4f; style = android.graphics.Paint.Style.STROKE
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(4f, 3f), 0f)
        }
        fun pt(mm: Double) = (mm * 72.0 / 25.4).toFloat()
        for (g in guides) canvas.drawLine(pt(g.x1), pt(g.y1), pt(g.x2), pt(g.y2), paint)
    }

    /** Print attributes that make the print dialog offer exactly this stock (custom media size, no margins). */
    fun printAttributes(format: LabelFormat): PrintAttributes {
        return PrintAttributes.Builder()
            .setMediaSize(mediaSize(format))
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .setResolution(PrintAttributes.Resolution("300", "300 dpi", 300, 300))
            .build()
    }

    /**
     * The media the print dialog should select. A sheet is a standard A4: a real printer matches [PrintAttributes.MediaSize.ISO_A4]
     * by its id, while a look-alike custom size would be rescaled and shift the label grid. Roll and single-label stock
     * has no standard id, so it is a custom size named like its dimensions ("62 × 38 mm").
     */
    fun mediaSize(format: LabelFormat): PrintAttributes.MediaSize {
        when (format.paper) {
            PaperSize.A4 -> return PrintAttributes.MediaSize.ISO_A4
            PaperSize.LETTER -> return PrintAttributes.MediaSize.NA_LETTER
            null -> Unit
        }
        val portrait = format.pageWidthMm <= format.pageHeightMm
        val w = if (portrait) format.pageWidthMils else format.pageHeightMils
        val h = if (portrait) format.pageHeightMils else format.pageWidthMils
        val label = "${mm(format.pageWidthMm)} × ${mm(format.pageHeightMm)} mm"
        val media = PrintAttributes.MediaSize("fieldtick_${format.name.lowercase()}", label, w, h)
        return if (portrait) media else media.asLandscape()
    }

    private fun mm(v: Double): String = if (v == v.toInt().toDouble()) v.toInt().toString() else v.toString()

    /** A [PrintDocumentAdapter] that hands the finished PDF [file] to the print service. */
    fun printAdapter(file: File, jobName: String, pageCount: Int): PrintDocumentAdapter = object : PrintDocumentAdapter() {
        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes?,
            cancellationSignal: CancellationSignal?,
            callback: LayoutResultCallback,
            extras: android.os.Bundle?,
        ) {
            if (cancellationSignal?.isCanceled == true) return callback.onLayoutCancelled()
            val info = PrintDocumentInfo.Builder(jobName)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(pageCount)
                .build()
            callback.onLayoutFinished(info, true)
        }

        override fun onWrite(pages: Array<out PageRange>?, destination: ParcelFileDescriptor, cancellationSignal: CancellationSignal?, callback: WriteResultCallback) {
            Thread {
                try {
                    FileInputStream(file).use { input ->
                        FileOutputStream(destination.fileDescriptor).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                if (cancellationSignal?.isCanceled == true) return@Thread callback.onWriteCancelled()
                                val n = input.read(buffer)
                                if (n < 0) break
                                output.write(buffer, 0, n)
                            }
                        }
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback.onWriteFailed(e.message)
                }
            }.start()
        }
    }
}
