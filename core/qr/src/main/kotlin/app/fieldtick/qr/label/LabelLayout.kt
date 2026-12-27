package app.fieldtick.qr.label

import kotlin.math.min
import kotlin.math.roundToInt

/** A rectangle in millimetres, origin top-left. */
data class RectMm(val left: Double, val top: Double, val width: Double, val height: Double) {
    val right get() = left + width
    val bottom get() = top + height
}

/** Plain paper sizes for tiled labels. */
enum class PaperSize(val widthMm: Double, val heightMm: Double) {
    A4(210.0, 297.0), LETTER(215.9, 279.4);

    companion object {
        /** Letter in the countries that use it, A4 everywhere else. */
        fun forCountry(country: String?): PaperSize = if (country?.uppercase() in setOf("US", "CA", "MX", "PH", "CL", "CO", "VE", "CR", "GT", "PA", "DO")) LETTER else A4
    }
}

/**
 * A label stock or sheet layout. Presets: [BROTHER_DK_62] (62 mm roll, 62 x 38 mm per label), [LABEL_50x30], [A4_3X8]
 * (3 x 8 labels of 63.5 x 33.9 mm, Avery L7159 / Herma 4677 pitch) and any [tiled] sheet of plain paper: labels of a
 * chosen size packed into a grid with cut guides, for scissors. Sizes are in millimetres; [mmToPt] converts to PDF
 * points (1/72 in). The [name] identifies the format (and rebuilds it with [valueOf]).
 */
data class LabelFormat(
    val name: String,
    val pageWidthMm: Double,
    val pageHeightMm: Double,
    val labelWidthMm: Double,
    val labelHeightMm: Double,
    val columns: Int,
    val rows: Int,
    val marginLeftMm: Double,
    val marginTopMm: Double,
    val gapXMm: Double,
    val gapYMm: Double,
    /** Standard paper this page is (the print dialog then selects it by id), or null for roll / single-label stock. */
    val paper: PaperSize? = null,
    /** Draw dashed cut guides between and around the tiles. */
    val cutGuides: Boolean = false,
) {
    /** Labels on one page. */
    val perPage: Int get() = columns * rows

    /** True for sheet stock where earlier cells may already be used up (so a start cell makes sense). */
    val isSheet: Boolean get() = perPage > 1

    /** Page size in PDF points (1/72 in). */
    val pageWidthPt: Int get() = mmToPt(pageWidthMm)
    val pageHeightPt: Int get() = mmToPt(pageHeightMm)

    /** Page size in thousandths of an inch (what `PrintAttributes.MediaSize` uses). */
    val pageWidthMils: Int get() = (pageWidthMm / 25.4 * 1000).roundToInt()
    val pageHeightMils: Int get() = (pageHeightMm / 25.4 * 1000).roundToInt()

    override fun toString() = name

    companion object {
        val BROTHER_DK_62 = LabelFormat("BROTHER_DK_62", 62.0, 38.0, 62.0, 38.0, 1, 1, 0.0, 0.0, 0.0, 0.0)
        val LABEL_50x30 = LabelFormat("LABEL_50x30", 50.0, 30.0, 50.0, 30.0, 1, 1, 0.0, 0.0, 0.0, 0.0)
        val A4_3X8 = LabelFormat("A4_3X8", 210.0, 297.0, 63.5, 33.9, 3, 8, 7.25, 12.9, 2.5, 0.0, paper = PaperSize.A4)

        /** The fixed presets (the tiled formats are built on demand). */
        val entries: List<LabelFormat> = listOf(BROTHER_DK_62, LABEL_50x30, A4_3X8)

        /** Smallest page margin of a tiled sheet: home printers cannot print closer to the edge. */
        const val MIN_PAGE_MARGIN_MM = 5.0

        /** Rebuilds a format from its [name]: a preset or `tile:<PAPER>:<w>x<h>:<gutter>` (mm, one decimal at most). */
        fun valueOf(name: String): LabelFormat {
            entries.firstOrNull { it.name == name }?.let { return it }
            val m = Regex("tile:(A4|LETTER):(\\d+(?:\\.\\d)?)x(\\d+(?:\\.\\d)?):(\\d+(?:\\.\\d)?)").matchEntire(name)
                ?: throw IllegalArgumentException("unknown label format $name")
            return requireNotNull(tiled(PaperSize.valueOf(m.groupValues[1]), m.groupValues[2].toDouble(), m.groupValues[3].toDouble(), m.groupValues[4].toDouble())) { "tile too big for the paper: $name" }
        }

        /**
         * Tiles of [tileW] x [tileH] mm with [gutterMm] between them on [paper], as many as fit inside page margins of at
         * least [MIN_PAGE_MARGIN_MM], the grid centred, with cut guides. Null when not even one tile fits.
         */
        fun tiled(paper: PaperSize, tileW: Double, tileH: Double, gutterMm: Double): LabelFormat? {
            if (tileW < 15.0 || tileH < 10.0 || gutterMm < 0.0) return null
            val usableW = paper.widthMm - 2 * MIN_PAGE_MARGIN_MM
            val usableH = paper.heightMm - 2 * MIN_PAGE_MARGIN_MM
            val cols = Math.floor((usableW + gutterMm + 1e-9) / (tileW + gutterMm)).toInt()
            val rows = Math.floor((usableH + gutterMm + 1e-9) / (tileH + gutterMm)).toInt()
            if (cols < 1 || rows < 1) return null
            val gridW = cols * tileW + (cols - 1) * gutterMm
            val gridH = rows * tileH + (rows - 1) * gutterMm
            fun fmt(v: Double) = if (v == Math.floor(v)) v.toInt().toString() else v.toString()
            return LabelFormat(
                "tile:${paper.name}:${fmt(tileW)}x${fmt(tileH)}:${fmt(gutterMm)}", paper.widthMm, paper.heightMm, tileW, tileH, cols, rows,
                (paper.widthMm - gridW) / 2, (paper.heightMm - gridH) / 2, gutterMm, gutterMm, paper = paper, cutGuides = true,
            )
        }
    }
}

fun mmToPt(mm: Double): Int = (mm * 72.0 / 25.4).roundToInt()

/** One label position: which label of the batch goes into [rect] (page coordinates, mm). */
data class LabelCell(val itemIndex: Int, val rect: RectMm)

/** A page of the output: its size and the cells to fill. */
data class LabelPage(val format: LabelFormat, val number: Int, val cells: List<LabelCell>)

/** Where the QR code and the text go inside one label. */
data class LabelBox(val qr: RectMm, val text: RectMm)

/** Pure layout maths for labels (no Android types, unit-tested). */
object LabelLayout {
    /** Largest QR square (with quiet zone) on any label, in mm. */
    const val MAX_QR_MM = 22.0

    /** A dashed cut line on a tiled page, in page millimetres (from x1,y1 to x2,y2). */
    data class Guide(val x1: Double, val y1: Double, val x2: Double, val y2: Double)

    /** Mark length beyond the grid, in the page margin (outside every label). */
    const val GUIDE_OVERSHOOT_MM = 3.0

    /**
     * Cut guides of a tiled [format]: a line on every tile edge (in the middle of the gutter where there is one), running
     * through the whole grid and [GUIDE_OVERSHOOT_MM] beyond it, so the marks sit in the margin and between the tiles,
     * never on a label's content (labels keep a padding inside their tile).
     */
    fun cutGuides(format: LabelFormat): List<Guide> {
        if (!format.cutGuides) return emptyList()
        val gridW = format.columns * format.labelWidthMm + (format.columns - 1) * format.gapXMm
        val gridH = format.rows * format.labelHeightMm + (format.rows - 1) * format.gapYMm
        val left = format.marginLeftMm
        val top = format.marginTopMm
        val out = ArrayList<Guide>()
        fun xs(): List<Double> = (0..format.columns).map { i ->
            when (i) {
                0 -> left
                format.columns -> left + gridW
                else -> left + i * format.labelWidthMm + (i - 1) * format.gapXMm + format.gapXMm / 2
            }
        }
        fun ys(): List<Double> = (0..format.rows).map { i ->
            when (i) {
                0 -> top
                format.rows -> top + gridH
                else -> top + i * format.labelHeightMm + (i - 1) * format.gapYMm + format.gapYMm / 2
            }
        }
        for (x in xs()) out += Guide(x, top - GUIDE_OVERSHOOT_MM, x, top + gridH + GUIDE_OVERSHOOT_MM)
        for (y in ys()) out += Guide(left - GUIDE_OVERSHOOT_MM, y, left + gridW + GUIDE_OVERSHOOT_MM, y)
        return out
    }

    /**
     * Distributes [count] labels over pages of [format]. On sheet stock the first [startCell] cells (0-based, row by
     * row) are skipped because they were used already; single-label stock ignores it. An empty batch has no pages.
     */
    fun paginate(format: LabelFormat, count: Int, startCell: Int = 0): List<LabelPage> {
        if (count <= 0) return emptyList()
        val skip = if (format.isSheet) startCell.coerceIn(0, format.perPage - 1) else 0
        val pages = ArrayList<LabelPage>()
        var item = 0
        var slot = skip
        while (item < count) {
            val cells = ArrayList<LabelCell>()
            while (slot < format.perPage && item < count) {
                cells += LabelCell(item++, cellRect(format, slot))
                slot++
            }
            pages += LabelPage(format, pages.size + 1, cells)
            slot = 0
        }
        return pages
    }

    /** Number of pages [paginate] produces. */
    fun pageCount(format: LabelFormat, count: Int, startCell: Int = 0): Int = paginate(format, count, startCell).size

    /** Rectangle of cell [slot] (row-major) on its page. */
    fun cellRect(format: LabelFormat, slot: Int): RectMm {
        val col = slot % format.columns
        val row = slot / format.columns
        return RectMm(
            format.marginLeftMm + col * (format.labelWidthMm + format.gapXMm),
            format.marginTopMm + row * (format.labelHeightMm + format.gapYMm),
            format.labelWidthMm,
            format.labelHeightMm,
        )
    }

    /**
     * Splits a label [cell] into the QR square (left, the full height minus padding, at most 45 % of the width and
     * [MAX_QR_MM]) and the text column to its right. The QR square includes the quiet zone, so it may touch the
     * padding. The code is deliberately small: the details beside it are what people read; a version-5 code (41
     * modules with the quiet zone) at 22 mm still has 0.54 mm modules, above the 0.4 mm floor for reliable scanning.
     */
    fun box(cell: RectMm): LabelBox {
        val pad = min(cell.width, cell.height) * 0.06
        val side = min(min(cell.height - 2 * pad, cell.width * 0.45), MAX_QR_MM)
        val qr = RectMm(cell.left + pad, cell.top + (cell.height - side) / 2, side, side)
        val textLeft = qr.right + pad
        val text = RectMm(textLeft, cell.top + pad, cell.right - pad - textLeft, cell.height - 2 * pad)
        return LabelBox(qr, text)
    }
}
