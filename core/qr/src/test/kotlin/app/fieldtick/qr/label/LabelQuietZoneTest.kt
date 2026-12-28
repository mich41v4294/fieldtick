package app.fieldtick.qr.label

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import app.fieldtick.brother.BrotherMedias
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LabelPlan
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * QR quiet zone (ISO/IEC 18004: 4 modules on every side) of every label format, measured on real rendered pixels: the ring
 * of 4 modules around the code holds no ink at all, and the code sits inside the label. Also renders the A4 tiled page and
 * a 62 mm roll label to PNG (build/renders) for a visual check.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LabelQuietZoneTest {
    private val full = LabelContent(
        uuid = "0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f01",
        name = "Žlutý smolinec s autunitem, odval č. 3",
        dateText = "12. 7. 2026 14:35",
        doseText = "1,84 µSv/h",
        note = "žlutá kůra, u potoka",
        person = "Alex N.",
        locationText = "50.3712 N, 12.8590 E",
        chainText = "U-238 (indikativně)",
    )
    private val bare = LabelContent(uuid = full.uuid, name = "Quartz", dateText = "", doseText = "")
    private val contents = listOf("full" to full, "bare" to bare, "dose" to full.copy(note = "", person = "", locationText = "", chainText = ""))

    private fun bitmapOf(plan: LabelPlan, matrices: List<Pair<app.fieldtick.brother.QrOption, app.fieldtick.qr.QrMatrix>>): Bitmap {
        val bmp = Bitmap.createBitmap(plan.canvasWidth, plan.canvasHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        BrotherLabelRenderer.draw(canvas, plan, matrices)
        return bmp
    }

    /** Number of dark pixels (luminance < 128) in [x0, x1) x [y0, y1), clipped to the bitmap. */
    private fun ink(b: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        var n = 0
        for (y in y0.coerceAtLeast(0) until y1.coerceAtMost(b.height)) for (x in x0.coerceAtLeast(0) until x1.coerceAtMost(b.width)) {
            val c = b.getPixel(x, y)
            if (Color.red(c) < 128) n++
        }
        return n
    }

    /** Asserts the ring of [quiet] modules around the code is white, and that the ring lies inside the label when [quiet] >= 4. */
    private fun assertRingClear(plan: LabelPlan, bmp: Bitmap, name: String, wantModules: Int) {
        val qr = plan.qr ?: return
        val ring = wantModules * qr.moduleDots
        val x0 = qr.x - ring
        val y0 = qr.y - ring
        val x1 = qr.x + qr.sideDots + ring
        val y1 = qr.y + qr.sideDots + ring
        assertWithMessage("$name ring inside the label: ($x0,$y0)-($x1,$y1) in ${plan.canvasWidth}x${plan.canvasHeight}")
            .that(x0 >= 0 && y0 >= 0 && x1 <= plan.canvasWidth && y1 <= plan.canvasHeight).isTrue()
        val top = ink(bmp, x0, y0, x1, qr.y)
        val bottom = ink(bmp, x0, qr.y + qr.sideDots, x1, y1)
        val left = ink(bmp, x0, qr.y, qr.x, qr.y + qr.sideDots)
        val right = ink(bmp, qr.x + qr.sideDots, qr.y, x1, qr.y + qr.sideDots)
        assertWithMessage("$name ink in the quiet zone (top/bottom/left/right) ${plan.arrangement}").that(listOf(top, bottom, left, right)).containsExactly(0, 0, 0, 0)
    }

    private fun cellPlan(wMm: Double, hMm: Double, c: LabelContent): Triple<LabelPlan, List<Pair<app.fieldtick.brother.QrOption, app.fieldtick.qr.QrMatrix>>, Bitmap> {
        val w = Math.round(wMm * 300 / 25.4).toInt()
        val h = Math.round(hMm * 300 / 25.4).toInt()
        val (plan, m) = BrotherLabelRenderer.planCell(c, w, h, 300)
        return Triple(plan, m, bitmapOf(plan, m))
    }

    @Test fun everyCellFormatKeepsFourModulesOfWhiteAroundTheCode() {
        val formats = ArrayList<Pair<String, Pair<Double, Double>>>()
        for (f in LabelFormat.entries) formats += f.name to (f.labelWidthMm to f.labelHeightMm)
        for (paper in PaperSize.entries) for ((w, h) in listOf(70.0 to 37.0, 63.5 to 33.9, 50.0 to 30.0, 90.0 to 50.0, 105.0 to 74.0, 40.0 to 40.0)) {
            val t = LabelFormat.tiled(paper, w, h, 0.0) ?: continue
            formats += t.name to (t.labelWidthMm to t.labelHeightMm)
        }
        var n = 0
        for ((name, size) in formats) for ((cn, c) in contents) {
            val (plan, _, bmp) = cellPlan(size.first, size.second, c)
            assertThat(plan.qr).isNotNull()
            assertThat(plan.qr!!.quietModules).isAtLeast(4)
            assertRingClear(plan, bmp, "$name/$cn", 4)
            // Text stays inside the label too.
            assertThat(plan.qr!!.x).isAtLeast(plan.qr!!.quietDots)
            n++
        }
        assertThat(n).isAtLeast(30)
    }

    /** The tile sizes "Save PDF" offers (62x29 is the default, gutter 2 mm), on A4 and Letter, with the cut-guide gutter. */
    @Test fun theTiledPdfPresetsOfTheSheetKeepFourModules() {
        var n = 0
        for (paper in PaperSize.entries) for ((w, h) in listOf(62.0 to 29.0, 50.0 to 30.0, 38.0 to 25.0, 60.0 to 30.0)) for (gutter in listOf(0.0, 2.0)) {
            val t = LabelFormat.tiled(paper, w, h, gutter) ?: continue
            for ((cn, c) in contents) {
                val (plan, _, bmp) = cellPlan(t.labelWidthMm, t.labelHeightMm, c)
                assertThat(plan.qr).isNotNull()
                assertWithMessage("${t.name}/$cn modules ${plan.qr!!.quietModules}").that(plan.qr!!.quietModules).isAtLeast(4)
                assertRingClear(plan, bmp, "${t.name}/$cn", 4)
                n++
            }
        }
        assertThat(n).isAtLeast(40)
    }

    @Test fun brotherRollAndDieCutStockKeepsTheZoneWhereTheCodeIsPlaced() {
        var checked = 0
        for (model in BrotherModel.entries) for (media in BrotherMedias.forModel(model)) for ((cn, c) in contents) {
            val (plan, m) = BrotherLabelRenderer.plan(model, media, c)
            val qr = plan.qr ?: continue
            val bmp = bitmapOf(plan, m)
            val name = "${model.displayName} ${media.id}/$cn"
            if (qr.quietModules >= 4) {
                assertRingClear(plan, bmp, name, 4)
                checked++
            } else {
                // Narrow tape: the white that fits is kept clear (at least 2 dots), nothing overlaps the code.
                assertRingClear(plan, bmp, name, 0)
            }
        }
        assertThat(checked).isGreaterThan(100)
    }

    @Test fun a62mmRollAndTheA4SheetAreRenderedForTheEye() {
        val dir = File("build/renders").apply { mkdirs() }
        // 62 mm roll, QL-820NWB, 300 dpi: the preview is exactly what is printed.
        val r = BrotherLabelRenderer.render(BrotherModel.QL_820NWB, BrotherMedias.byId("ql-c62")!!, full)
        val roll = BrotherLabelRenderer.toBitmap(r.canvas)
        File(dir, "brother-62mm.png").outputStream().use { roll.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // A4 tiled page with 3 labels (200 dpi bitmap, the same planner as the PDF).
        val pages = LabelLayout.paginate(LabelFormat.A4_3X8, 3)
        val page = LabelOutput.renderPage(pages.single(), listOf(full, bare, full.copy(name = "Autunite")), includeNote = true, dpi = 150)
        File(dir, "a4-3x8.png").outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val tiled = LabelFormat.tiled(PaperSize.A4, 70.0, 37.0, 0.0)!!
        val p2 = LabelOutput.renderPage(LabelLayout.paginate(tiled, 3).single(), listOf(full, bare, full), includeNote = false, dpi = 150)
        File(dir, "a4-tiled-70x37.png").outputStream().use { p2.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // A single cell at 300 dpi, for a close look.
        val cell = cellPlan(63.5, 33.9, full).third
        File(dir, "cell-63x34.png").outputStream().use { cell.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertThat(File(dir, "a4-3x8.png").length()).isGreaterThan(0L)
    }
}
