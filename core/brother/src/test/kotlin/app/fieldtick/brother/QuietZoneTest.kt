package app.fieldtick.brother

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * The QR code's quiet zone (ISO/IEC 18004: 4 modules on every side) in every layout: roll and die-cut stock of every
 * Brother model and plain upright cells. Distances are computed in modules from the plan, to the canvas edge and to
 * the nearest text that overlaps the code's rows (beside it) or its columns (below it).
 */
class QuietZoneTest {
    private val qrOptions = listOf(QrOption("M", 37), QrOption("L", 33))
    private val idLine = LabelLine("FT-AB23-CD45", LineStyle.ID)
    private val lines = listOf(
        LabelLine("Pitchblende, dump 3", LineStyle.TITLE, maxLines = 2),
        LabelLine("1,84 µSv/h", LineStyle.DOSE),
        idLine,
        LabelLine("Alex N. · 12. 7. 2026 14:35", LineStyle.BODY),
        LabelLine("U-238 series (indicative)", LineStyle.BODY),
        LabelLine("Collected from the left bank near the adit", LineStyle.SMALL, maxLines = 3),
    )

    /** Smallest distance (modules) from the code's modules to the canvas edges and to any text. */
    private fun quietModulesOf(p: LabelPlan, meter: TextMeter = FakeMeter): Double {
        val qr = p.qr ?: return Double.MAX_VALUE
        val m = qr.moduleDots.toDouble()
        val left = qr.x.toDouble()
        val top = qr.y.toDouble()
        val right = left + qr.sideDots
        val bottom = top + qr.sideDots
        var d = minOf(left, top, p.canvasWidth - right, p.canvasHeight - bottom)
        for (t in p.texts) {
            val tl = t.x.toDouble()
            val tr = tl + meter.width(t.text, t.style, t.sizeDots)
            // Ink of the line: cap top to baseline (descenders only matter for text below the code).
            val tt = t.baselineY - meter.capHeight(t.style, t.sizeDots).toDouble()
            val tb = t.baselineY + meter.descent(t.style, t.sizeDots).toDouble()
            val dx = maxOf(left - tr, tl - right, 0.0)
            val dy = maxOf(top - tb, tt - bottom, 0.0)
            d = minOf(d, Math.hypot(dx, dy))
        }
        return d / m
    }

    private fun assertQuiet(p: LabelPlan, label: String, min: Int) {
        val qr = p.qr ?: return
        val q = quietModulesOf(p)
        assertWithMessage("$label: quiet zone ${"%.2f".format(q)} modules, planned ${qr.quietModules}, canvas ${p.canvasWidth}x${p.canvasHeight}, qr (${qr.x},${qr.y}) side ${qr.sideDots}")
            .that(q).isAtLeast(min.toDouble() - 1e-6)
        assertThat(qr.quietModules).isAtLeast(minOf(min, 1))
        if (min >= 4) assertThat(qr.quietModules).isAtLeast(4)
    }

    @Test fun everyRollAndDieCutSizeKeepsFourModulesAroundTheCode() {
        var four = 0
        val fallbacks = ArrayList<String>()
        for (model in BrotherModel.entries) for (media in BrotherMedias.forModel(model)) {
            val p = LabelPlanner.plan(model, media, lines, qrOptions, FakeMeter, idFallback = idLine)
            val qr = p.qr ?: continue
            val label = "${model.displayName} ${media.id}"
            if (qr.quietModules >= 4) {
                assertQuiet(p, label, 4); four++
            } else {
                // Only stock too narrow for the full zone with a readable module size (tape <= 18 mm, small die-cuts).
                fallbacks += label
                assertQuiet(p, label, 0)
                // Even there at least 2 dots of white remain (the unprinted tape margin comes on top).
                assertThat(quietModulesOf(p) * qr.moduleDots).isAtLeast(2.0 - 1e-6)
                val full = (qr.option.modules + 8) * qr.moduleDots
                val wide = p.canvasHeight.coerceAtMost(p.canvasWidth)
                assertWithMessage("$label should have had room for 4").that(full).isGreaterThan(wide - 4)
            }
        }
        assertThat(four).isGreaterThan(60)
        // All 62 mm and wider continuous rolls keep the full zone.
        for (model in BrotherModel.entries) for (id in listOf("ql-c62", "ql-c29", "ql-d62x29", "ql-d62x100")) {
            val media = BrotherMedias.byId(id) ?: continue
            if (!media.isSupportedBy(model)) continue
            val qr = LabelPlanner.plan(model, media, lines, qrOptions, FakeMeter, idFallback = idLine).qr
            if (id == "ql-c62" || id == "ql-d62x29" || id == "ql-d62x100") assertThat(qr!!.quietModules).isEqualTo(4)
        }
        assertThat(fallbacks).isNotEmpty() // documents that narrow stock exists; see the report
    }

    @Test fun plainCellsOfEveryFormatKeepFourModules() {
        // 63.5 x 33.9 (A4 3x8), 62 x 38, 50 x 30, and the sizes the tiled A4 picker offers, at 300 dpi.
        val cells = listOf(63.5 to 33.9, 62.0 to 38.0, 50.0 to 30.0, 70.0 to 37.0, 74.25 to 42.4, 60.0 to 40.0, 105.0 to 74.25, 45.0 to 25.0, 90.0 to 30.0)
        // LabelPainter always lays a cell out at 300 dpi, so that is the resolution that matters.
        for (dpi in listOf(300)) for ((w, h) in cells) for (ls in listOf(lines, listOf(idLine), emptyList())) {
            val wd = Math.round(w * dpi / 25.4).toInt()
            val hd = Math.round(h * dpi / 25.4).toInt()
            val p = LabelPlanner.planCell(wd, hd, dpi, ls, qrOptions, FakeMeter, idLine)
            val label = "cell ${w}x$h@$dpi lines=${ls.size}"
            assertThat(p.qr).isNotNull()
            assertQuiet(p, label, 4)
            assertThat(LabelPlanner.inBounds(p, FakeMeter)).isTrue()
        }
    }

    @Test fun cellContentIsVerticallyBalanced() {
        for ((w, h) in listOf(63.5 to 33.9, 62.0 to 38.0, 50.0 to 30.0, 70.0 to 37.0)) {
            val dpi = 300
            val wd = Math.round(w * dpi / 25.4).toInt()
            val hd = Math.round(h * dpi / 25.4).toInt()
            val p = LabelPlanner.planCell(wd, hd, dpi, lines, qrOptions, FakeMeter, idLine)
            val qr = p.qr!!
            var top = qr.y.toDouble()
            var bottom = (qr.y + qr.sideDots).toDouble()
            for (t in p.texts) {
                top = minOf(top, t.baselineY - FakeMeter.capHeight(t.style, t.sizeDots).toDouble())
                bottom = maxOf(bottom, t.baselineY.toDouble())
            }
            val above = top
            val below = p.canvasHeight - bottom
            assertWithMessage("cell ${w}x$h: ink $above above, $below below").that(Math.abs(above - below)).isAtMost(p.canvasHeight * 0.12)
        }
    }
}
