package app.fieldtick.qr.label

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import app.fieldtick.brother.BitImage
import app.fieldtick.brother.BrotherMedia
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LabelLine
import app.fieldtick.brother.LabelPlan
import app.fieldtick.brother.LabelPlanner
import app.fieldtick.brother.LineStyle
import app.fieldtick.brother.PlanOptions
import app.fieldtick.brother.QrOption
import app.fieldtick.brother.TextMeter
import app.fieldtick.qr.QrEcc
import app.fieldtick.qr.QrEncoder
import app.fieldtick.qr.QrMatrix

/**
 * Draws a sample label for a Brother printer: the plan (pure geometry in printer dots, see [LabelPlanner]) is painted
 * into an ARGB bitmap at the printer's native resolution and thresholded to a 1-bit [BitImage]. The same image feeds
 * the preview and the raster encoder, so the preview is exactly what is printed.
 */
object BrotherLabelRenderer {
    /** [canvas] is the label as the designer sees it (upright text); [head] is the image to rasterize (rotated for narrow stock). */
    class Rendered(val plan: LabelPlan, val canvas: BitImage, val head: BitImage)

    /** Luminance below this is black. Anti-aliased text is thresholded a little lighter than half so thin strokes survive. */
    const val THRESHOLD = 150

    /** The text lines of [c], most important first (the planner drops from the end). Blank values are skipped. */
    fun linesOf(c: LabelContent): List<LabelLine> = buildList {
        if (c.name.isNotBlank()) add(LabelLine(c.name.trim(), LineStyle.TITLE, maxLines = 2))
        if (c.doseText.isNotBlank()) add(LabelLine(c.doseText.trim(), LineStyle.DOSE))
        if (c.showId) add(LabelLine(c.labelId, LineStyle.ID))
        if (c.dateText.isNotBlank()) add(LabelLine(c.dateText.trim(), LineStyle.BODY))
        if (c.chainText.isNotBlank()) add(LabelLine(c.chainText.trim(), LineStyle.BODY))
        if (c.person.isNotBlank()) add(LabelLine(c.person.trim(), LineStyle.BODY))
        if (c.locationText.isNotBlank()) add(LabelLine(c.locationText.trim(), LineStyle.BODY))
        if (c.note.isNotBlank()) add(LabelLine(c.note.trim(), LineStyle.SMALL, maxLines = 3))
    }

    private val idLine = { c: LabelContent -> LabelLine(c.labelId, LineStyle.ID) }

    /** QR encodings to try, in order of preference: ECC M (more robust), then L (fewer modules for narrow tape). */
    private fun qrMatrices(c: LabelContent): List<Pair<QrOption, QrMatrix>> =
        listOf(QrEcc.M, QrEcc.L).mapNotNull { ecc ->
            runCatching { QrEncoder.encode(c.qrPayload, ecc) }.getOrNull()?.let { QrOption(ecc.name, it.size) to it }
        }

    fun plan(model: BrotherModel, media: BrotherMedia, c: LabelContent, o: PlanOptions = PlanOptions()): Pair<LabelPlan, List<Pair<QrOption, QrMatrix>>> {
        val matrices = qrMatrices(c)
        val meter = PaintMeter()
        val plan = LabelPlanner.plan(model, media, linesOf(c), matrices.map { it.first }, meter, idFallback = idLine(c), o = o)
        return plan to matrices
    }

    /** Layout of a plain upright cell (PDF / PNG labels, sheets, tiles) of [widthDots] x [heightDots] at [dpi]. */
    fun planCell(c: LabelContent, widthDots: Int, heightDots: Int, dpi: Int, o: PlanOptions = PlanOptions()): Pair<LabelPlan, List<Pair<QrOption, QrMatrix>>> {
        val matrices = qrMatrices(c)
        val plan = LabelPlanner.planCell(widthDots, heightDots, dpi, linesOf(c), matrices.map { it.first }, PaintMeter(), idLine(c), o)
        return plan to matrices
    }

    fun render(model: BrotherModel, media: BrotherMedia, c: LabelContent, rotate180: Boolean = false, o: PlanOptions = PlanOptions()): Rendered {
        val (plan, matrices) = plan(model, media, c, o)
        val bmp = Bitmap.createBitmap(plan.canvasWidth, plan.canvasHeight, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            draw(canvas, plan, matrices)
            val pixels = IntArray(bmp.width * bmp.height)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            val bits = BitImage.fromArgb(pixels, bmp.width, bmp.height, THRESHOLD)
            return Rendered(plan, bits, plan.toHeadImage(bits, rotate180))
        } finally {
            bmp.recycle()
        }
    }

    internal fun draw(canvas: Canvas, plan: LabelPlan, matrices: List<Pair<QrOption, QrMatrix>>) {
        plan.qr?.let { qr ->
            val matrix = matrices.first { it.first == qr.option }.second
            val paint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL; isAntiAlias = false }
            val m = qr.moduleDots
            for (y in 0 until matrix.size) for (x in 0 until matrix.size) {
                if (matrix[x, y]) {
                    val left = (qr.x + x * m).toFloat()
                    val top = (qr.y + y * m).toFloat()
                    canvas.drawRect(left, top, left + m, top + m, paint)
                }
            }
        }
        val fonts = PaintMeter()
        for (t in plan.texts) canvas.drawText(t.text, t.x, t.baselineY, fonts.paint(t.style, t.sizeDots))
    }

    /** A 1-bit image as a black-on-white ARGB bitmap, [scale] pixels per dot (the preview). */
    fun toBitmap(image: BitImage, scale: Int = 1): Bitmap {
        require(scale >= 1)
        val w = image.width * scale
        val h = image.height * scale
        val px = IntArray(w * h) { Color.WHITE }
        for (y in 0 until image.height) for (x in 0 until image.width) if (image[x, y]) {
            for (dy in 0 until scale) java.util.Arrays.fill(px, (y * scale + dy) * w + x * scale, (y * scale + dy) * w + x * scale + scale, Color.BLACK)
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Text metrics and paints per style, backed by Android's `Paint` (so planner and painter agree on every width). */
    class PaintMeter : TextMeter {
        private val cache = HashMap<LineStyle, Paint>()

        fun paint(style: LineStyle, size: Float): Paint {
            val p = cache.getOrPut(style) {
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.BLACK
                    typeface = when (style) {
                        LineStyle.TITLE -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        LineStyle.DOSE -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                        LineStyle.ID -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        LineStyle.BODY -> Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                        LineStyle.SMALL -> Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                    }
                    // Stay on the pixel grid: fractional glyph positions blur at 1-bit.
                    // Tabular figures keep the ID and the dose rate evenly spaced.
                    if (style == LineStyle.ID || style == LineStyle.DOSE) fontFeatureSettings = "tnum"
                    isSubpixelText = false
                    isLinearText = false
                }
            }
            p.textSize = size
            return p
        }

        override fun width(text: String, style: LineStyle, sizeDots: Float): Float = paint(style, sizeDots).measureText(text)
        override fun ascent(style: LineStyle, sizeDots: Float): Float = -paint(style, sizeDots).fontMetrics.ascent
        override fun descent(style: LineStyle, sizeDots: Float): Float = paint(style, sizeDots).fontMetrics.descent
        override fun capHeight(style: LineStyle, sizeDots: Float): Float {
            val r = android.graphics.Rect()
            paint(style, sizeDots).getTextBounds("H", 0, 1, r)
            return (-r.top).toFloat().takeIf { it > 0f } ?: (sizeDots * 0.72f)
        }
        override fun lineHeight(style: LineStyle, sizeDots: Float): Float = ascent(style, sizeDots) + descent(style, sizeDots) + sizeDots * 0.08f
    }
}
