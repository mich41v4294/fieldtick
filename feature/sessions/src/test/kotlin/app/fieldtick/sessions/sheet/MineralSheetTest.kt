package app.fieldtick.sessions.sheet

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.qr.FindLink
import app.fieldtick.qr.label.LabelLayout
import app.fieldtick.qr.label.PaperSize
import app.fieldtick.qr.label.RectMm
import app.fieldtick.sessions.fixtures.CatalogueFixtures.item
import app.fieldtick.sessions.fixtures.FakeData
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MineralSheetTest {
    private val res = ApplicationProvider.getApplicationContext<android.content.Context>().resources
    private val en = Locale.US
    private val zone = FakeData.zone

    private fun build(items: List<app.fieldtick.sessions.model.CatalogueItem>, options: MineralSheetOptions = MineralSheetOptions(), blur: Int = 0) =
        MineralCards.build(items, options, res, en, zone, DoseRateUnit.MICRO_SV_H, blur, 480) { _, _ -> null }

    // ---- layout maths (what the PDF is drawn from) -----------------------------------------------

    private fun inside(inner: RectMm, outer: RectMm) =
        inner.left >= outer.left - 1e-6 && inner.top >= outer.top - 1e-6 && inner.right <= outer.right + 1e-6 && inner.bottom <= outer.bottom + 1e-6

    private fun overlap(a: RectMm, b: RectMm) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    @Test fun cataloguePageHoldsEightCardsOnA4AndLetterWithCutGuides() {
        for (paper in PaperSize.entries) {
            val f = MineralSheetPdf.catalogueFormat(paper)
            assertThat(f.columns).isEqualTo(2)
            assertThat(f.rows).isEqualTo(4)
            assertThat(f.cutGuides).isTrue()
            assertThat(f.paper).isEqualTo(paper)
            // 2 x 4 grid inside the page with the printable margin, centred.
            assertThat(f.marginLeftMm).isAtLeast(app.fieldtick.qr.label.LabelFormat.MIN_PAGE_MARGIN_MM)
            assertThat(f.marginTopMm).isAtLeast(app.fieldtick.qr.label.LabelFormat.MIN_PAGE_MARGIN_MM)
            assertThat(LabelLayout.cutGuides(f)).isNotEmpty()
            assertThat(MineralSheetPdf.pageCount(f, 8)).isEqualTo(1)
            assertThat(MineralSheetPdf.pageCount(f, 9)).isEqualTo(2)
            assertThat(MineralSheetPdf.pageCount(f, 200)).isEqualTo(25)
        }
    }

    @Test fun singleRockSheetIsOneFullPagePerRock() {
        val a4 = MineralSheetPdf.singleFormat(PaperSize.A4)
        assertThat(a4.pageWidthPt).isEqualTo(595)
        assertThat(a4.pageHeightPt).isEqualTo(842)
        assertThat(a4.perPage).isEqualTo(1)
        assertThat(MineralSheetPdf.pageCount(a4, 3)).isEqualTo(3)
        val letter = MineralSheetPdf.singleFormat(PaperSize.LETTER)
        assertThat(letter.pageWidthPt).isEqualTo(612)
        assertThat(letter.pageHeightPt).isEqualTo(792)
    }

    @Test fun cardPartsStayInsideTheCardAndNeverOverlap() {
        for (paper in PaperSize.entries) for (hasPhoto in listOf(true, false)) for (hasQr in listOf(true, false)) {
            val grid = MineralSheetPdf.catalogueFormat(paper)
            val page = LabelLayout.paginate(grid, 8).single()
            for (cell in page.cells) {
                val b = MineralCardLayout.boxes(cell.rect, hasPhoto, hasQr)
                assertThat(b.fullPage).isFalse()
                val parts = listOfNotNull(b.photo, b.title, b.rows, b.qr, b.footer)
                parts.forEach { assertThat(inside(it, cell.rect)).isTrue() }
                // The text blocks are stacked, the photo is beside them, the QR code is above the footer.
                assertThat(overlap(b.title, b.rows)).isFalse()
                assertThat(overlap(b.rows, b.footer)).isFalse()
                b.photo?.let { assertThat(overlap(it, b.title)).isFalse(); assertThat(overlap(it, b.rows)).isFalse(); assertThat(overlap(it, b.footer)).isFalse() }
                b.qr?.let {
                    assertThat(overlap(it, b.footer)).isFalse()
                    assertThat(overlap(it, b.title)).isFalse()
                    assertThat(overlap(it, b.rows)).isFalse()
                    b.photo?.let { p -> assertThat(overlap(it, p)).isFalse() }
                }
                if (hasQr) assertThat(b.qr!!.width).isAtLeast(MineralCardLayout.MIN_QR_MM)
            }
        }
        val full = MineralCardLayout.boxes(RectMm(0.0, 0.0, 210.0, 297.0), hasPhoto = true, hasQr = true)
        assertThat(full.fullPage).isTrue()
        listOfNotNull(full.photo, full.title, full.rows, full.qr, full.footer).forEach { assertThat(inside(it, RectMm(0.0, 0.0, 210.0, 297.0))).isTrue() }
        assertThat(overlap(full.photo!!, full.rows)).isFalse()
        assertThat(overlap(full.qr!!, full.footer)).isFalse()
        // The rows box spans the text column; the painter keeps rows left of the QR code where they meet it.
        assertThat(full.qr!!.left).isAtLeast(full.rows.left)
        assertThat(full.qr!!.width).isAtLeast(MineralCardLayout.MIN_QR_MM)
    }

    @Test fun qrCodeOfACardStaysScannableSize() {
        // The find link (~70 chars) is a version-4/5 symbol: 33-37 modules + 8 quiet. At 18 mm a module is >= 0.4 mm.
        val link = FindLink.forUuid("0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f10")!!
        val m = app.fieldtick.qr.QrEncoder.encode(link.toUri())
        val modules = m.size + 2 * app.fieldtick.qr.QR_QUIET_MODULES
        assertThat(MineralCardLayout.MIN_QR_MM / modules).isAtLeast(0.4)
    }

    // ---- card content and privacy ---------------------------------------------------------------

    @Test fun cardShowsValueWithUncertaintyUnitChainAndDetector() {
        val c = build(listOf(item(1, "Autunit", net = 1.84, sigma = 0.06, hint = "URANIUM", site = "Halda Jáchymov", standard = true))).single()
        val rows = c.rows.toMap()
        // Three significant digits at most, the unit always present, micro sign U+00B5 (PDF, like the other exports).
        assertThat(rows.getValue(res.getString(app.fieldtick.sessions.R.string.st_ms_row_score))).isEqualTo("1.84\u00A0±\u00A00.06\u00A0\u00B5Sv/h")
        assertThat(rows.getValue(res.getString(app.fieldtick.sessions.R.string.st_ms_row_chain))).contains("U-238")
        assertThat(rows.getValue(res.getString(app.fieldtick.sessions.R.string.st_ms_row_chain))).contains("medium")
        assertThat(rows.getValue(res.getString(app.fieldtick.sessions.R.string.st_ms_row_detector))).isEqualTo("RC-110")
        assertThat(rows.getValue(res.getString(app.fieldtick.sessions.R.string.st_ms_row_measurement))).contains("Standard protocol")
        assertThat(c.title).isEqualTo("Autunit")
        assertThat(c.subtitle).contains("Halda Jáchymov")
        assertThat(c.qrPayload).isEqualTo("fieldtick://find/0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f01?l=" + FindLink.forUuid("0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f01")!!.labelId)
        assertThat(c.footer).contains("not a laboratory analysis")
    }

    @Test fun rockWithoutBackgroundPrintsContactDoseNotANetClaim() {
        val c = build(listOf(item(2, net = 0.4, bg = false))).single()
        val labels = c.rows.map { it.first }
        assertThat(labels).contains(res.getString(app.fieldtick.sessions.R.string.st_ms_row_contact))
        assertThat(labels).doesNotContain(res.getString(app.fieldtick.sessions.R.string.st_ms_row_score))
        assertThat(labels).doesNotContain(res.getString(app.fieldtick.sessions.R.string.st_ms_row_ratio))
    }

    @Test fun coordinatesAreOffByDefaultAndNeverPrintedForOthersFinds() {
        val own = item(3, site = "Svornost", lat = 50.37291, lon = 12.91864)
        assertThat(MineralCards.placeText(own, MineralSheetOptions(), 0)).isEqualTo("Svornost")
        assertThat(MineralCards.placeText(own, MineralSheetOptions(place = false), 0)).isEmpty()
        // Opted in: rounded with the sharing blur, never more precise than it.
        val blurred = MineralCards.placeText(own, MineralSheetOptions(coordinates = true), 500)
        assertThat(blurred).startsWith("Svornost · ")
        assertThat(blurred).doesNotContain("50.37291")
        assertThat(MineralCards.placeText(own, MineralSheetOptions(coordinates = true), 0)).contains("50.37291")
        // A find kept from a friend or imported from a trip never prints a position, even when asked.
        val friend = item(4, site = "Svornost", observer = "Petr", originLabel = "group:abc")
        assertThat(MineralCards.placeText(friend, MineralSheetOptions(coordinates = true), 0)).isEqualTo("Svornost")
        val imported = item(5, site = "", originLabel = "Trip · Jana")
        assertThat(MineralCards.placeText(imported, MineralSheetOptions(coordinates = true), 0)).isEmpty()
        assertThat(imported.coordinatesAllowed).isFalse()
        // A quick rock measurement without a find has no place at all.
        val stand = app.fieldtick.sessions.model.Catalogue.items(emptyList(), listOf(own.rock)) { "x" }.single()
        assertThat(stand.coordinatesAllowed).isFalse()
        assertThat(build(listOf(stand)).single().qrPayload).isNull()
    }

    @Test fun qrAndPhotoAndNoteAreOptional() {
        val i = item(6, note = "žlutá kůra,\n u potoka", photo = true)
        val all = build(listOf(i)).single()
        assertThat(all.qrPayload).isNotNull()
        assertThat(all.photo).isNotNull()
        assertThat(all.note).isEqualTo("žlutá kůra, u potoka")
        val none = build(listOf(i), MineralSheetOptions(photo = false, note = false, qr = false)).single()
        assertThat(none.qrPayload).isNull()
        assertThat(none.photo).isNull()
        assertThat(none.placeholderGlyph).isEmpty()
        assertThat(none.note).isEmpty()
    }

    @Test fun cardsRoundTripThroughSupportedLanguages() {
        for (tag in listOf("cs-CZ", "sk-SK")) {
            val c = build(listOf(item(7, "Žíla", net = 0.84, sigma = 0.07, hint = "THORIUM")).map { it }).single()
            assertThat(c.rows).isNotEmpty()
            // The decimal comma is a presentation matter of the locale; the structure is the same.
            val loc = Locale.forLanguageTag(tag)
            val cs = MineralCards.build(listOf(item(7, "Žíla", net = 0.84, sigma = 0.07, hint = "THORIUM")), MineralSheetOptions(), res, loc, zone, DoseRateUnit.MICRO_SV_H, 0, 480) { _, _ -> null }.single()
            assertThat(cs.rows.first().second).contains("0,84")
        }
    }

    @Test fun pdfCardsUseTheMicroSignOfTheOtherExports() {
        val c = build(listOf(item(1, "Rock", net = 1.84, sigma = 0.06, hint = "URANIUM"))).single()
        val text = c.rows.joinToString { it.second }
        assertThat(text).contains("\u00B5Sv/h")
        assertThat(text).doesNotContain("\u03BC")
    }

    // ---- drawing --------------------------------------------------------------------------------

    private fun inkShare(b: Bitmap): Double {
        var ink = 0
        for (y in 0 until b.height step 2) for (x in 0 until b.width step 2) if (b.getPixel(x, y) != Color.WHITE) ink++
        return ink.toDouble() / ((b.width / 2) * (b.height / 2))
    }

    @Test fun pagesRenderAtTheRightSizeWithContentOnlyInsideCards() {
        val cards = build((1L..3L).map { item(it, "Rock $it", hint = "URANIUM", site = "Jáchymov") })
        val single = MineralSheetPdf.renderPage(MineralSheetPdf.singleFormat(PaperSize.A4), cards, 0, 50)
        assertThat(single.width).isEqualTo(413)
        assertThat(single.height).isEqualTo(585)
        assertThat(inkShare(single)).isGreaterThan(0.01)
        val grid = MineralSheetPdf.renderPage(MineralSheetPdf.catalogueFormat(PaperSize.LETTER), cards, 0, 50)
        assertThat(grid.width).isEqualTo(425)
        assertThat(inkShare(grid)).isGreaterThan(0.01)
        // 3 of 8 cells used: the bottom rows of the page stay blank except for the cut guides.
        assertThat(grid.getPixel(grid.width / 4, (grid.height * 0.9).toInt())).isEqualTo(Color.WHITE)
    }

    @Test fun pageOutOfRangeIsRejected() {
        val cards = build(listOf(item(1)))
        assertThat(runCatching { MineralSheetPdf.renderPage(MineralSheetPdf.singleFormat(PaperSize.A4), cards, 1, 50) }.isFailure).isTrue()
    }

    /** Renders sample sheets to build/outputs/roborazzi for a visual check (never committed). */
    @Test fun writeSamplePagesForReview() {
        val photo = { _: app.fieldtick.sessions.model.PhotoRef, _: Int -> FakeData.photos.values.first().copy(Bitmap.Config.ARGB_8888, false) }
        val items = listOf(
            item(1, "Smolinec s autunitem", net = 1.84, sigma = 0.06, hint = "URANIUM", site = "Halda Jáchymov – šachta Svornost", photo = true, note = "Kus z odvalu pod šachtou, žlutozelené povlaky, černá žilka.", standard = true),
            item(2, "Thorianit? – Smolník", net = 0.31, sigma = 0.05, hint = "THORIUM", site = "Smolník", model = "RC-103"),
            item(3, "Žula", net = 0.12, sigma = 0.04, hint = "POTASSIUM"),
            item(4, "Neznámý vzorek bez pozadí", net = 0.55, bg = false),
        )
        val cards = MineralCards.build(items, MineralSheetOptions(), res, Locale.forLanguageTag("cs-CZ"), zone, DoseRateUnit.MICRO_SV_H, 500, 480, photo)
        val dir = File("build/outputs/roborazzi").apply { mkdirs() }
        fun save(name: String, b: Bitmap) = File(dir, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        save("mineral_sheet_page_a4_cs.png", MineralSheetPdf.renderPage(MineralSheetPdf.singleFormat(PaperSize.A4), MineralCards.build(items, MineralSheetOptions(), res, Locale.forLanguageTag("cs-CZ"), zone, DoseRateUnit.MICRO_SV_H, 500, 1100, photo), 0, 100))
        save("mineral_sheet_grid_a4_cs.png", MineralSheetPdf.renderPage(MineralSheetPdf.catalogueFormat(PaperSize.A4), cards, 0, 110))
        save("mineral_sheet_grid_letter_en.png", MineralSheetPdf.renderPage(MineralSheetPdf.catalogueFormat(PaperSize.LETTER), MineralCards.build(items, MineralSheetOptions(), res, Locale.US, zone, DoseRateUnit.MICRO_SV_H, 500, 480, photo), 0, 110))
        assertThat(File(dir, "mineral_sheet_grid_a4_cs.png").length()).isGreaterThan(1000L)
    }
}
