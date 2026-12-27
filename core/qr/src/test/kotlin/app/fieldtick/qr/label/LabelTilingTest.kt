package app.fieldtick.qr.label

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LabelTilingTest {
    private fun tiled(p: PaperSize, w: Double, h: Double, g: Double) = LabelFormat.tiled(p, w, h, g)!!

    @Test fun tilesPerPageForCommonSizesAndPapers() {
        // A4: 210 x 297 with 5 mm margins = 200 x 287 usable.
        assertThat(tiled(PaperSize.A4, 62.0, 29.0, 0.0).let { it.columns to it.rows }).isEqualTo(3 to 9)
        assertThat(tiled(PaperSize.A4, 50.0, 30.0, 2.0).let { it.columns to it.rows }).isEqualTo(3 to 9)
        assertThat(tiled(PaperSize.A4, 38.0, 25.0, 0.0).let { it.columns to it.rows }).isEqualTo(5 to 11)
        assertThat(tiled(PaperSize.A4, 38.0, 25.0, 2.0).let { it.columns to it.rows }).isEqualTo(5 to 10)
        // Letter: 215.9 x 279.4 -> 205.9 x 269.4 usable.
        assertThat(tiled(PaperSize.LETTER, 62.0, 29.0, 0.0).let { it.columns to it.rows }).isEqualTo(3 to 9)
        assertThat(tiled(PaperSize.LETTER, 38.0, 25.0, 0.0).let { it.columns to it.rows }).isEqualTo(5 to 10)
        // Too big for the paper / silly sizes.
        assertThat(LabelFormat.tiled(PaperSize.A4, 250.0, 29.0, 0.0)).isNull()
        assertThat(LabelFormat.tiled(PaperSize.A4, 5.0, 5.0, 0.0)).isNull()
    }

    @Test fun marginsStaySafeForHomePrintersAndTheGridIsCentred() {
        for (p in PaperSize.entries) for ((w, h) in listOf(62.0 to 29.0, 50.0 to 30.0, 38.0 to 25.0, 100.0 to 60.0)) for (g in listOf(0.0, 2.0)) {
            val f = tiled(p, w, h, g)
            val gridW = f.columns * w + (f.columns - 1) * g
            val gridH = f.rows * h + (f.rows - 1) * g
            assertThat(f.marginLeftMm).isAtLeast(LabelFormat.MIN_PAGE_MARGIN_MM - 1e-9)
            assertThat(f.marginTopMm).isAtLeast(LabelFormat.MIN_PAGE_MARGIN_MM - 1e-9)
            assertThat(f.marginLeftMm + gridW).isAtMost(p.widthMm - LabelFormat.MIN_PAGE_MARGIN_MM + 1e-9)
            assertThat(f.marginTopMm + gridH).isAtMost(p.heightMm - LabelFormat.MIN_PAGE_MARGIN_MM + 1e-9)
            assertThat(f.marginLeftMm - (p.widthMm - gridW - f.marginLeftMm)).isWithin(1e-9).of(0.0)
            // Guides run 3 mm into the margin, which is at least 5 mm: still on the sheet.
            val gs = LabelLayout.cutGuides(f)
            assertThat(gs.minOf { minOf(it.x1, it.x2) }).isAtLeast(0.0)
            assertThat(gs.maxOf { maxOf(it.x1, it.x2) }).isAtMost(p.widthMm)
            assertThat(gs.maxOf { maxOf(it.y1, it.y2) }).isAtMost(p.heightMm)
        }
    }

    @Test fun nameRoundTripAndPaperByCountry() {
        val f = tiled(PaperSize.LETTER, 38.0, 25.5, 2.0)
        assertThat(LabelFormat.valueOf(f.name)).isEqualTo(f)
        assertThat(LabelFormat.valueOf("A4_3X8")).isEqualTo(LabelFormat.A4_3X8)
        assertThat(PaperSize.forCountry("US")).isEqualTo(PaperSize.LETTER)
        assertThat(PaperSize.forCountry("CZ")).isEqualTo(PaperSize.A4)
        assertThat(PaperSize.forCountry(null)).isEqualTo(PaperSize.A4)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { LabelFormat.valueOf("nonsense") }
    }

    @Test fun pagesAndStartPositionGeneralisedToTiles() {
        val f = tiled(PaperSize.A4, 62.0, 29.0, 0.0) // 27 per page
        assertThat(LabelLayout.pageCount(f, 27)).isEqualTo(1)
        assertThat(LabelLayout.pageCount(f, 28)).isEqualTo(2)
        assertThat(LabelLayout.pageCount(f, 24, startCell = 5)).isEqualTo(2) // 22 left on page 1
        val pages = LabelLayout.paginate(f, 30, startCell = 26)
        assertThat(pages.map { it.cells.size }).containsExactly(1, 27, 2).inOrder()
        assertThat(pages[0].cells.single().rect.left).isWithin(1e-9).of(f.marginLeftMm + 2 * 62.0)
    }

    @Test fun cutGuidesSitOnTileEdgesAndNeverCrossALabel() {
        for (g in listOf(0.0, 2.0)) {
            val f = tiled(PaperSize.A4, 50.0, 30.0, g)
            val gs = LabelLayout.cutGuides(f)
            assertThat(gs).hasSize((f.columns + 1) + (f.rows + 1))
            // No guide passes through the inside of any tile (inset 0.5 mm: the labels keep that padding).
            val tiles = LabelLayout.paginate(f, f.perPage).single().cells.map { it.rect }
            for (gd in gs) for (t in tiles) {
                val vertical = gd.x1 == gd.x2
                if (vertical) assertThat(gd.x1 > t.left + 0.5 && gd.x1 < t.right - 0.5 && gd.y1 < t.bottom && gd.y2 > t.top).isFalse()
                else assertThat(gd.y1 > t.top + 0.5 && gd.y1 < t.bottom - 0.5 && gd.x1 < t.right && gd.x2 > t.left).isFalse()
            }
            // Marks stick out beyond the grid by 3 mm (outside all labels).
            val grid = f.marginTopMm
            assertThat(gs.first { it.x1 == it.x2 }.y1).isWithin(1e-9).of(grid - LabelLayout.GUIDE_OVERSHOOT_MM)
        }
        assertThat(LabelLayout.cutGuides(LabelFormat.A4_3X8)).isEmpty() // adhesive sheets are cut by the manufacturer
    }
}
