package app.fieldtick.sessions.sheet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import app.fieldtick.qr.QR_QUIET_MODULES
import app.fieldtick.qr.QrEncoder
import app.fieldtick.qr.QrMatrix
import app.fieldtick.qr.label.LabelFormat
import app.fieldtick.qr.label.LabelLayout
import app.fieldtick.qr.label.LabelPage
import app.fieldtick.qr.label.PaperSize
import app.fieldtick.qr.label.RectMm
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One mineral card: a rock with its photo, measured values and the small QR code that opens the find. Everything is
 * preformatted by the caller (language, units, rounding, privacy), so drawing needs no knowledge of finds or settings.
 * The QR carries only [qrPayload] (the find link: UUID and label ID, no place, no dose).
 */
class MineralCard(
    val title: String,
    /** Date and place, already formatted and already privacy-filtered. */
    val subtitle: String,
    /** (label, value) lines in print order: net at contact ± σ, × background, chain, detector … */
    val rows: List<Pair<String, String>>,
    val note: String = "",
    /** Loads the photo when the card is drawn (so a long catalogue never holds every bitmap at once); null = no photo. */
    val photo: (() -> Bitmap?)? = null,
    /** Shown in the photo's place when there is no photo: the chain glyph ("U", "Th", "K", "?"). */
    val placeholderGlyph: String = "",
    val qrPayload: String? = null,
    /** The printed label ID (FT-XXXX-XXXX), small, beside the QR code. */
    val labelId: String = "",
    /** The standing "indicative, not a laboratory analysis" line. */
    val footer: String = "",
)

/** Where the parts of one card go, in millimetres (page coordinates). Pure maths, unit-tested. */
data class MineralCardBoxes(
    val photo: RectMm?,
    val title: RectMm,
    val rows: RectMm,
    val qr: RectMm?,
    val footer: RectMm,
    /** A whole page (photo on top, text below) rather than one of a grid of cards (photo left, text right). */
    val fullPage: Boolean,
)

object MineralCardLayout {
    /** Smallest QR square (with its quiet zone) that still scans from a printout: 0.4 mm modules of a 45-module symbol. */
    const val MIN_QR_MM = 18.0

    /** A card at least this wide gets the full-page layout. */
    const val FULL_PAGE_MIN_WIDTH_MM = 150.0

    fun boxes(cell: RectMm, hasPhoto: Boolean, hasQr: Boolean): MineralCardBoxes =
        if (cell.width >= FULL_PAGE_MIN_WIDTH_MM) fullPage(cell, hasPhoto, hasQr) else card(cell, hasPhoto, hasQr)

    private fun fullPage(cell: RectMm, hasPhoto: Boolean, hasQr: Boolean): MineralCardBoxes {
        val pad = 16.0
        val left = cell.left + pad
        val width = cell.width - 2 * pad
        val title = RectMm(left, cell.top + pad, width, 22.0)
        val photoH = if (hasPhoto) min(cell.height * 0.38, width * 0.75) else 0.0
        val photo = if (hasPhoto) RectMm(left, title.bottom + 4.0, width, photoH) else null
        val footer = RectMm(left, cell.bottom - pad - 9.0, width, 9.0)
        val qrSide = if (hasQr) 32.0 else 0.0
        val qr = if (hasQr) RectMm(cell.right - pad - qrSide, footer.top - 4.0 - qrSide, qrSide, qrSide) else null
        val rowsTop = (photo?.bottom ?: title.bottom) + 6.0
        val rows = RectMm(left, rowsTop, width, max(0.0, footer.top - 4.0 - rowsTop))
        return MineralCardBoxes(photo, title, rows, qr, footer, fullPage = true)
    }

    private fun card(cell: RectMm, hasPhoto: Boolean, hasQr: Boolean): MineralCardBoxes {
        val pad = min(cell.width, cell.height) * 0.05
        val inner = RectMm(cell.left + pad, cell.top + pad, cell.width - 2 * pad, cell.height - 2 * pad)
        val qrSide = if (hasQr) MIN_QR_MM else 0.0
        // The left column holds the photo with the QR code under it; the text column gets the whole rest of the width.
        val photoSide = min(inner.width * 0.30, inner.height - if (hasQr) qrSide + 2.0 else 0.0)
        val photo = if (hasPhoto) RectMm(inner.left, inner.top, photoSide, photoSide) else null
        val colW = max(if (hasPhoto) photoSide else 0.0, qrSide)
        val qr = if (hasQr) RectMm(inner.left + (colW - qrSide) / 2, (photo?.bottom?.plus(2.0)) ?: inner.top, qrSide, qrSide) else null
        val textLeft = inner.left + colW + if (colW > 0.0) pad else 0.0
        val textW = inner.right - textLeft
        val footer = RectMm(textLeft, inner.bottom - 3.2, textW, 3.2)
        val title = RectMm(textLeft, inner.top, textW, 5.6)
        val rowsTop = title.bottom + 3.4
        val rows = RectMm(textLeft, rowsTop, textW, max(0.0, footer.top - 1.0 - rowsTop))
        return MineralCardBoxes(photo, title, rows, qr, footer, fullPage = false)
    }

    /** The tile grid of a catalogue page: [columns] x [rows] cards of 95 x 64 mm without gutter (cut guides between). */
    const val CARD_W_MM = 95.0
    const val CARD_H_MM = 64.0
}

/** Formats and PDF/bitmap output of mineral sheets. */
object MineralSheetPdf {
    /** One rock per A4 / Letter page. */
    fun singleFormat(paper: PaperSize): LabelFormat = LabelFormat(
        "MINERAL_${paper.name}", paper.widthMm, paper.heightMm, paper.widthMm, paper.heightMm, 1, 1, 0.0, 0.0, 0.0, 0.0, paper = paper,
    )

    /** A grid of cards (2 x 4 on A4, 2 x 4 on Letter) with dashed cut guides; never null for A4 / Letter. */
    fun catalogueFormat(paper: PaperSize): LabelFormat =
        requireNotNull(LabelFormat.tiled(paper, MineralCardLayout.CARD_W_MM, MineralCardLayout.CARD_H_MM, 0.0)) { "card does not fit $paper" }

    fun pageCount(format: LabelFormat, cards: Int): Int = LabelLayout.pageCount(format, cards)

    /** Writes [cards] as a PDF, one page per [LabelLayout.paginate] page; returns the page count. */
    fun writePdf(format: LabelFormat, cards: List<MineralCard>, out: OutputStream): Int {
        val pages = LabelLayout.paginate(format, cards.size)
        val doc = PdfDocument()
        try {
            for (page in pages) {
                val info = PdfDocument.PageInfo.Builder(format.pageWidthPt, format.pageHeightPt, page.number).create()
                val p = doc.startPage(info)
                drawPage(p.canvas, page, cards)
                doc.finishPage(p)
            }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
        return pages.size
    }

    /** A white bitmap of page [index] at [dpi] (the preview in the options sheet, and what tests look at). */
    fun renderPage(format: LabelFormat, cards: List<MineralCard>, index: Int, dpi: Int): Bitmap {
        val pages = LabelLayout.paginate(format, cards.size)
        require(index in pages.indices) { "no page $index" }
        val w = (format.pageWidthMm / 25.4 * dpi).roundToInt().coerceAtLeast(1)
        val h = (format.pageHeightMm / 25.4 * dpi).roundToInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        canvas.scale(dpi / 72f, dpi / 72f)
        drawPage(canvas, pages[index], cards)
        return bmp
    }

    /** Longer side of the photo decoded for a card of a catalogue grid / for a full page: enough for 300 dpi at that size. */
    const val PHOTO_PX_CARD = 480
    const val PHOTO_PX_PAGE = 1100

    private fun drawPage(canvas: Canvas, page: LabelPage, cards: List<MineralCard>) {
        for (cell in page.cells) MineralCardPainter.draw(canvas, cell.rect, cards[cell.itemIndex])
        drawGuides(canvas, page.format)
    }

    /** The same dashed cut guides the label sheets use, on the card edges and in the margin beyond the grid. */
    private fun drawGuides(canvas: Canvas, format: LabelFormat) {
        val guides = LabelLayout.cutGuides(format)
        if (guides.isEmpty()) return
        val paint = Paint().apply {
            color = Color.BLACK; strokeWidth = 0.4f; style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(4f, 3f), 0f)
        }
        fun pt(mm: Double) = (mm * 72.0 / 25.4).toFloat()
        for (g in guides) canvas.drawLine(pt(g.x1), pt(g.y1), pt(g.x2), pt(g.y2), paint)
    }
}

/** Draws one [MineralCard] into a cell. The canvas is in PDF points (1/72 in); everything is black on white. */
internal object MineralCardPainter {
    private fun pt(mm: Double): Float = (mm * 72.0 / 25.4).toFloat()
    private fun rect(r: RectMm) = RectF(pt(r.left), pt(r.top), pt(r.right), pt(r.bottom))

    private fun paint(sizePt: Float, bold: Boolean = false, grey: Boolean = false, mono: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sizePt
        color = if (grey) Color.rgb(90, 90, 90) else Color.BLACK
        typeface = if (mono) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    /** One text line fitted into [widthPt]: ellipsized, never wrapped. Returns its height. */
    private fun line(canvas: Canvas, rawText: String, x: Float, y: Float, widthPt: Float, p: TextPaint): Float {
        val text = rawText.replace("\u2060", "") // exported PDF: no invisible word joiners
        if (text.isBlank() || widthPt <= 0f) return 0f
        val shown = TextUtils.ellipsize(text, p, widthPt, TextUtils.TruncateAt.END).toString()
        val fm = p.fontMetrics
        canvas.drawText(shown, x, y - fm.ascent, p)
        return fm.descent - fm.ascent
    }

    /** Wrapped text of at most [maxLines] lines; returns its height. */
    private fun block(canvas: Canvas, rawText: String, x: Float, y: Float, widthPt: Float, p: TextPaint, maxLines: Int, heightLimit: Float): Float {
        val text = rawText.replace("\u2060", "")
        if (text.isBlank() || widthPt <= 0f || maxLines < 1) return 0f
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, p, widthPt.toInt().coerceAtLeast(1))
            .setMaxLines(maxLines).setEllipsize(TextUtils.TruncateAt.END).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        // Never draw past the limit: drop trailing lines that do not fit instead of overlapping the next block.
        var lines = layout.lineCount
        while (lines > 0 && layout.getLineBottom(lines - 1) > heightLimit) lines--
        if (lines == 0) return 0f
        canvas.save()
        canvas.translate(x, y)
        canvas.clipRect(0f, 0f, widthPt, layout.getLineBottom(lines - 1).toFloat())
        layout.draw(canvas)
        canvas.restore()
        return layout.getLineBottom(lines - 1).toFloat()
    }

    /** Width available to a row whose bottom edge is at [bottomPt]: narrower where the QR code stands beside it. */
    private fun rowWidthPt(b: MineralCardBoxes, bottomPt: Float): Float {
        val qr = b.qr ?: return pt(b.rows.width)
        val clear = pt(qr.top) - 1f
        return if (bottomPt <= clear) pt(b.rows.width) else max(0f, pt(qr.left - b.rows.left) - pt(1.5))
    }

    fun draw(canvas: Canvas, cell: RectMm, card: MineralCard) {
        val qr = card.qrPayload?.let { runCatching { QrEncoder.encode(it) }.getOrNull() }
        val hasPhoto = card.photo != null || card.placeholderGlyph.isNotEmpty()
        val b = MineralCardLayout.boxes(cell, hasPhoto, qr != null)
        canvas.save()
        canvas.clipRect(rect(cell))
        // Photo or placeholder.
        b.photo?.let { box ->
            val r = rect(box)
            val bmp = card.photo?.invoke()
            if (bmp != null) {
                drawCropped(canvas, bmp, r)
                bmp.recycle()
            } else {
                canvas.drawRoundRect(r, pt(2.0), pt(2.0), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(232, 232, 232) })
                val g = paint(min(r.width(), r.height()) * 0.42f, bold = true, grey = true)
                val tw = g.measureText(card.placeholderGlyph)
                canvas.drawText(card.placeholderGlyph, r.centerX() - tw / 2, r.centerY() - (g.fontMetrics.ascent + g.fontMetrics.descent) / 2, g)
            }
            canvas.drawRoundRect(r, pt(2.0), pt(2.0), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(150, 150, 150); style = Paint.Style.STROKE; strokeWidth = 0.5f })
        }
        // Title and subtitle.
        val tb = b.title
        val titleSize = if (b.fullPage) 24f else 14f
        val used = line(canvas, card.title, pt(tb.left), pt(tb.top), pt(tb.width), paint(titleSize, bold = true))
        var rowsTop = b.rows.top
        if (card.subtitle.isNotBlank()) {
            val subY = pt(tb.top) + used + 1.5f
            val subH = line(canvas, card.subtitle, pt(tb.left), subY, pt(tb.width), paint(if (b.fullPage) 11f else 7f, grey = true))
            val subBottom = (subY + subH) * 25.4 / 72.0
            if (!b.fullPage) rowsTop = max(rowsTop, subBottom + 1.2)
        }
        // Measured values.
        val rowsBottom = pt(b.rows.bottom)
        var y = pt(rowsTop)
        val labelP = paint(if (b.fullPage) 8.5f else 5.6f, grey = true)
        val valueP = paint(if (b.fullPage) 13f else 8.2f, bold = true)
        val gap = if (b.fullPage) 5f else 1.6f
        for ((label, value) in card.rows) {
            val labelH = labelP.fontMetrics.let { it.descent - it.ascent }
            val valueH = valueP.fontMetrics.let { it.descent - it.ascent }
            if (y + labelH + valueH > rowsBottom) break // a row that does not fit is left out, never overlapped
            val rowWidth = rowWidthPt(b, y + labelH + valueH)
            line(canvas, label, pt(b.rows.left), y, rowWidth, labelP)
            y += labelH
            line(canvas, value, pt(b.rows.left), y, rowWidth, valueP)
            y += valueH + gap
        }
        if (card.note.isNotBlank() && y + 8f < rowsBottom) {
            block(canvas, card.note, pt(b.rows.left), y, rowWidthPt(b, y + 20f), paint(if (b.fullPage) 10f else 6.2f), if (b.fullPage) 4 else 2, rowsBottom - y)
        }
        // QR code and label ID.
        if (qr != null && b.qr != null) {
            drawQr(canvas, qr, rect(b.qr))
            if (card.labelId.isNotBlank() && b.fullPage) {
                val idP = paint(8f, mono = true)
                val r = rect(b.qr)
                canvas.drawText(card.labelId, r.right - idP.measureText(card.labelId), r.bottom + 9f, idP)
            }
        }
        // Footer.
        line(canvas, card.footer, pt(b.footer.left), pt(b.footer.top), pt(b.footer.width), paint(if (b.fullPage) 7.5f else 4.6f, grey = true))
        canvas.restore()
    }

    private fun drawCropped(canvas: Canvas, bmp: Bitmap, dst: RectF) {
        val srcAspect = bmp.width.toFloat() / bmp.height
        val dstAspect = dst.width() / dst.height()
        val src = if (srcAspect > dstAspect) {
            val w = (bmp.height * dstAspect).toInt()
            android.graphics.Rect((bmp.width - w) / 2, 0, (bmp.width + w) / 2, bmp.height)
        } else {
            val h = (bmp.width / dstAspect).toInt()
            android.graphics.Rect(0, (bmp.height - h) / 2, bmp.width, (bmp.height + h) / 2)
        }
        canvas.save()
        val clip = android.graphics.Path().apply { addRoundRect(dst, pt(2.0), pt(2.0), android.graphics.Path.Direction.CW) }
        canvas.clipPath(clip)
        canvas.drawBitmap(bmp, src, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.restore()
    }

    /** Black modules on white with the standard quiet zone, as vector rects so it stays crisp in the PDF. */
    private fun drawQr(canvas: Canvas, m: QrMatrix, box: RectF) {
        canvas.drawRect(box, Paint().apply { color = Color.WHITE })
        val modules = m.size + 2 * QR_QUIET_MODULES
        val module = box.width() / modules
        val dark = Paint().apply { color = Color.BLACK }
        for (y in 0 until m.size) for (x in 0 until m.size) {
            if (!m[x, y]) continue
            val l = box.left + (x + QR_QUIET_MODULES) * module
            val t = box.top + (y + QR_QUIET_MODULES) * module
            canvas.drawRect(l, t, l + module + 0.05f, t + module + 0.05f, dark)
        }
    }

}
