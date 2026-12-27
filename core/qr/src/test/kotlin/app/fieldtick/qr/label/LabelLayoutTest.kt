package app.fieldtick.qr.label

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LabelLayoutTest {
    @Test
    fun pageSizes() {
        assertThat(LabelFormat.A4_3X8.pageWidthPt).isEqualTo(595)
        assertThat(LabelFormat.A4_3X8.pageHeightPt).isEqualTo(842)
        assertThat(LabelFormat.BROTHER_DK_62.pageWidthPt).isEqualTo(176)
        assertThat(LabelFormat.LABEL_50x30.pageWidthPt).isEqualTo(142)
        assertThat(LabelFormat.LABEL_50x30.pageHeightPt).isEqualTo(85)
        assertThat(LabelFormat.A4_3X8.pageWidthMils).isEqualTo(8268)
        assertThat(LabelFormat.A4_3X8.pageHeightMils).isEqualTo(11693)
        assertThat(LabelFormat.A4_3X8.perPage).isEqualTo(24)
    }

    @Test
    fun sheetPageCounts() {
        val f = LabelFormat.A4_3X8
        assertThat(LabelLayout.pageCount(f, 0)).isEqualTo(0)
        assertThat(LabelLayout.pageCount(f, 1)).isEqualTo(1)
        assertThat(LabelLayout.pageCount(f, 24)).isEqualTo(1)
        assertThat(LabelLayout.pageCount(f, 25)).isEqualTo(2)
        assertThat(LabelLayout.pageCount(f, 48)).isEqualTo(2)
        assertThat(LabelLayout.pageCount(f, 49)).isEqualTo(3)
    }

    @Test
    fun startCellSkipsUsedLabels() {
        val f = LabelFormat.A4_3X8
        // 24 labels from cell 5: 19 fit on the first page, 5 spill over.
        val pages = LabelLayout.paginate(f, 24, startCell = 5)
        assertThat(pages).hasSize(2)
        assertThat(pages[0].cells).hasSize(19)
        assertThat(pages[1].cells).hasSize(5)
        assertThat(pages[0].cells.first().rect).isEqualTo(LabelLayout.cellRect(f, 5))
        assertThat(pages[1].cells.first().rect).isEqualTo(LabelLayout.cellRect(f, 0))
        assertThat(LabelLayout.pageCount(f, 19, startCell = 5)).isEqualTo(1)
        assertThat(LabelLayout.pageCount(f, 20, startCell = 5)).isEqualTo(2)
        // Out-of-range start cells are clamped, not crashed on.
        assertThat(LabelLayout.pageCount(f, 2, startCell = 99)).isEqualTo(2)
        assertThat(LabelLayout.pageCount(f, 2, startCell = -4)).isEqualTo(1)
    }

    @Test
    fun singleLabelStockIsOnePagePerLabelAndIgnoresStartCell() {
        for (f in listOf(LabelFormat.BROTHER_DK_62, LabelFormat.LABEL_50x30)) {
            assertThat(LabelLayout.pageCount(f, 7, startCell = 3)).isEqualTo(7)
            assertThat(LabelLayout.paginate(f, 1)[0].cells.single().rect).isEqualTo(RectMm(0.0, 0.0, f.labelWidthMm, f.labelHeightMm))
        }
    }

    @Test
    fun everyLabelIsPlacedExactlyOnceInOrder() {
        val pages = LabelLayout.paginate(LabelFormat.A4_3X8, 60, startCell = 7)
        assertThat(pages.flatMap { it.cells }.map { it.itemIndex }).containsExactlyElementsIn((0 until 60).toList()).inOrder()
        assertThat(pages.map { it.number }).containsExactly(1, 2, 3).inOrder()
    }

    @Test
    fun sheetCellsStayOnThePageAndDoNotOverlap() {
        val f = LabelFormat.A4_3X8
        val rects = (0 until f.perPage).map { LabelLayout.cellRect(f, it) }
        for (r in rects) {
            assertThat(r.left).isAtLeast(0.0)
            assertThat(r.top).isAtLeast(0.0)
            assertThat(r.right).isAtMost(f.pageWidthMm)
            assertThat(r.bottom).isAtMost(f.pageHeightMm)
        }
        for (i in rects.indices) for (j in i + 1 until rects.size) {
            val a = rects[i]
            val b = rects[j]
            val overlap = a.left < b.right - 1e-6 && b.left < a.right - 1e-6 && a.top < b.bottom - 1e-6 && b.top < a.bottom - 1e-6
            assertThat(overlap).isFalse()
        }
        // Grid pitch of an L7159-style sheet.
        assertThat(rects[1].left - rects[0].left).isWithin(1e-9).of(66.0)
        assertThat(rects[3].top - rects[0].top).isWithin(1e-9).of(33.9)
    }

    @Test
    fun qrAndTextFitInsideTheirLabelAndDoNotOverlap() {
        for (f in LabelFormat.entries) {
            val cell = LabelLayout.cellRect(f, 0)
            val box = LabelLayout.box(cell)
            assertThat(box.qr.width).isEqualTo(box.qr.height)
            assertThat(box.qr.left).isAtLeast(cell.left)
            assertThat(box.qr.top).isAtLeast(cell.top)
            assertThat(box.qr.bottom).isAtMost(cell.bottom + 1e-9)
            assertThat(box.qr.right).isAtMost(box.text.left)
            assertThat(box.text.right).isAtMost(cell.right + 1e-9)
            assertThat(box.text.width).isGreaterThan(15.0)
            // A scannable symbol: at least 18 mm including the quiet zone on every stock.
            assertThat(box.qr.width).isAtLeast(18.0)
        }
    }
}
