package app.fieldtick.qr.label

import android.graphics.Canvas

/**
 * Draws one label into a cell. The canvas is in PDF points (1/72 in): a PDF page canvas as it is, a bitmap canvas after
 * `scale(dpi / 72f)`. Everything is black on white. The layout is the very same one the Brother printers get
 * ([app.fieldtick.brother.LabelPlanner]): QR code top aligned with the first line's cap height, a clear type hierarchy,
 * text sized to fill the width; the cell is laid out at 300 dpi and scaled to points.
 */
object LabelPainter {
    private const val DPI = 300

    fun draw(canvas: Canvas, cell: RectMm, label: LabelContent, includeNote: Boolean) {
        val content = if (includeNote) label else label.copy(note = "")
        val w = Math.round(cell.width * DPI / 25.4).toInt().coerceAtLeast(1)
        val h = Math.round(cell.height * DPI / 25.4).toInt().coerceAtLeast(1)
        val (plan, matrices) = BrotherLabelRenderer.planCell(content, w, h, DPI)
        canvas.save()
        canvas.translate((cell.left * 72.0 / 25.4).toFloat(), (cell.top * 72.0 / 25.4).toFloat())
        canvas.scale(72f / DPI, 72f / DPI)
        BrotherLabelRenderer.draw(canvas, plan, matrices)
        canvas.restore()
    }
}
