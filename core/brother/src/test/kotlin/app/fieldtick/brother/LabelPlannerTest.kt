package app.fieldtick.brother

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class LabelPlannerTest {
    private val qrOptions = listOf(QrOption("M", 37), QrOption("L", 33))
    private val idLine = LabelLine("FT-AB23-CD45", LineStyle.ID)

    private val fullLines = listOf(
        LabelLine("Pitchblende, dump 3", LineStyle.TITLE, maxLines = 2),
        idLine,
        LabelLine("Alex N. · 12. 7. 2026 14:35", LineStyle.BODY),
        LabelLine("50.3712 N, 12.8590 E (± 5 m)", LineStyle.BODY),
        LabelLine("U-238 series (indicative)", LineStyle.BODY),
        LabelLine("1,84 µSv/h", LineStyle.BODY),
        LabelLine("Collected from the left bank near the adit, second layer, wet", LineStyle.SMALL, maxLines = 3),
    )

    private fun plan(model: BrotherModel, media: BrotherMedia, lines: List<LabelLine> = fullLines) =
        LabelPlanner.plan(model, media, lines, qrOptions, FakeMeter, idFallback = idLine)

    @Test fun everyModelAndMediumGivesAValidLabelThatTheEncoderAccepts() {
        var count = 0
        for (model in BrotherModel.entries) for (media in BrotherMedias.forModel(model)) {
            for (lines in listOf(fullLines, listOf(idLine), emptyList())) {
                val p = plan(model, media, lines)
                val geo = media.geometryFor(model)
                val label = "${model.displayName} ${media.id}"
                // Canvas matches the printable area.
                if (p.landscape) {
                    assertThat(p.canvasHeight).isEqualTo(geo.printPins)
                    if (media.isFixedLength) assertThat(p.canvasWidth).isEqualTo(geo.printLengthDots)
                } else {
                    assertThat(p.canvasWidth).isEqualTo(geo.printPins)
                    if (media.isFixedLength) assertThat(p.canvasHeight).isEqualTo(geo.printLengthDots)
                }
                assertThat(p.lengthDots).isAtLeast(if (media.isFixedLength) 1 else model.family.minLengthDots)
                assertThat(p.lengthDots).isAtMost(model.family.maxLengthDots)
                // Nothing outside the printable area.
                assertWithMessage("$label bounds $p").that(LabelPlanner.inBounds(p, FakeMeter)).isTrue()
                // QR: integer modules at least the minimum module size, or deliberately omitted.
                val min = LabelPlanner.minModuleDots(model.family)
                val qr = p.qr
                if (qr != null) {
                    assertThat(qr.moduleDots).isAtLeast(min)
                    assertThat(model.family.dotsToMm(qr.moduleDots)).isAtLeast(0.4)
                    assertThat(p.qrOmitted).isFalse()
                } else {
                    assertThat(p.qrOmitted).isTrue()
                    // ID printed as text instead so that the label stays usable.
                    assertWithMessage("$label id text").that(p.texts.any { it.style == LineStyle.ID }).isTrue()
                }
                // The head image feeds the encoder without validation errors.
                val canvas = BitImage.blank(p.canvasWidth, p.canvasHeight)
                val head = p.toHeadImage(canvas)
                assertThat(head.width).isEqualTo(geo.printPins)
                val padded = if (media.isFixedLength) head else head.padBottom(maxOf(head.height, model.family.minLengthDots))
                RasterEncoder.validate(model, media, RasterPage(padded))
                count++
                assertThat(label).isNotEmpty()
            }
        }
        assertThat(count).isGreaterThan(100)
    }

    @Test fun theQrTopIsAlignedWithTheCapHeightOfTheFirstLine() {
        var checked = 0
        for (model in BrotherModel.entries) for (media in BrotherMedias.forModel(model)) {
            val p = plan(model, media)
            val qr = p.qr ?: continue
            val first = p.texts.firstOrNull() ?: continue
            if (p.arrangement != LabelArrangement.SIDE_BY_SIDE) continue
            val capTop = first.baselineY - FakeMeter.capHeight(first.style, first.sizeDots)
            assertThat(Math.abs(capTop - qr.y)).isAtMost(1f)
            checked++
        }
        assertThat(checked).isGreaterThan(40)
        // Also on a plain 50 x 30 mm cell at 300 dpi, and a 62 x 29 tile.
        for ((w, h) in listOf(591 to 354, 732 to 341)) {
            val c = LabelPlanner.planCell(w, h, 300, fullLines, qrOptions, FakeMeter, idLine)
            val first = c.texts.first()
            assertThat(Math.abs(first.baselineY - FakeMeter.capHeight(first.style, first.sizeDots) - c.qr!!.y)).isAtMost(1f)
            assertThat(LabelPlanner.inBounds(c, FakeMeter)).isTrue()
            assertThat(c.canvasWidth).isEqualTo(w)
            assertThat(c.canvasHeight).isEqualTo(h)
        }
    }

    @Test fun gutterBetweenQrAndTextIsOneQuietZoneAndMarginsAreEven() {
        val p = plan(BrotherModel.QL_820NWB, BrotherMedias.byId("ql-c62")!!)
        val qr = p.qr!!
        val quiet = 2 * qr.moduleDots
        assertThat(p.texts.minOf { it.x } - (qr.x + qr.sideDots)).isAtLeast(quiet.toFloat())
        assertThat(qr.x).isEqualTo(qr.quietDots)
        assertThat(qr.y).isAtLeast(p.padDots) // top aligned on an open roll (a little room for accents above the first line)
        assertThat(qr.y).isAtMost(p.padDots + 20)
    }

    @Test fun wideRollHasASmallQrOnTheLeftAndTheDetailsOnTheRight() {
        val m = BrotherMedias.byId("ql-c62")!!
        val p = plan(BrotherModel.QL_820NWB, m)
        assertThat(p.landscape).isFalse()
        assertThat(p.arrangement).isEqualTo(LabelArrangement.SIDE_BY_SIDE)
        val qr = p.qr!!
        // Small: at most about 18 mm including the quiet zone (the old PDF label used ~28 mm), and 62 mm width is not filled.
        val box = (qr.option.modules + 4) * qr.moduleDots
        assertThat(RasterFamily.QL_720.dotsToMm(box)).isAtMost(18.5)
        assertThat(RasterFamily.QL_720.dotsToMm(box)).isAtLeast(14.0)
        assertThat(qr.option.key).isEqualTo("M")
        assertThat(qr.x).isLessThan(RasterFamily.QL_720.mmToDots(4.0))
        // Details start to the right of the QR box with a quiet gap, and span the rest of the width.
        assertThat(p.texts).isNotEmpty()
        for (t in p.texts) assertThat(t.x).isAtLeast((qr.x + qr.sideDots + 2 * qr.moduleDots).toFloat())
        // Continuous roll: the length is whatever the content needs (not a fixed 38 mm), and at least the minimum.
        assertThat(p.canvasHeight).isAtLeast(RasterFamily.QL_720.minLengthDots)
        assertThat(p.dropped).isEmpty()
    }

    @Test fun continuousLengthGrowsWithTheText() {
        val m = BrotherMedias.byId("ql-c62")!!
        val short = plan(BrotherModel.QL_820NWB, m, listOf(LabelLine("Quartz", LineStyle.TITLE), idLine))
        val long = plan(BrotherModel.QL_820NWB, m)
        assertThat(long.canvasHeight).isGreaterThan(short.canvasHeight)
    }

    @Test fun narrowTapeRunsTheTextAlongTheTapeWithAFullHeightQr() {
        val m = BrotherMedias.byId("pt-tze24")!!
        val p = plan(BrotherModel.PT_P910BT, m)
        assertThat(p.landscape).isTrue()
        assertThat(p.canvasHeight).isEqualTo(320)
        val qr = p.qr!!
        assertThat(qr.option.key).isEqualTo("M") // 41 modules x 6 dots = 246 dots fits the 298 usable
        assertThat(qr.moduleDots).isEqualTo(6)
        assertThat(qr.y).isAtLeast(0)
    }

    @Test fun narrowestTapesOmitTheQrAndPrintTheId() {
        // 12 mm TZe on a 128 pin head: 70 dots across; 33 modules x 3 dots = 99 > 70.
        val p = plan(BrotherModel.PT_P750W, BrotherMedias.byId("pt-tze12")!!)
        assertThat(p.qr).isNull()
        assertThat(p.qrOmitted).isTrue()
        assertThat(p.texts.map { it.text }).contains("FT-AB23-CD45")
        // 12 mm TZe on the 360 dpi heads (150 dots) cannot take a 33 module code at 6 dots/module either.
        assertThat(plan(BrotherModel.PT_P910BT, BrotherMedias.byId("pt-tze12")!!).qr).isNull()
        // ...but 18 and 24 mm can (ECC L).
        assertThat(plan(BrotherModel.PT_P910BT, BrotherMedias.byId("pt-tze18")!!).qr).isNotNull()
        assertThat(plan(BrotherModel.PT_P750W, BrotherMedias.byId("pt-tze24")!!).qr).isNotNull()
        assertThat(plan(BrotherModel.PT_P750W, BrotherMedias.byId("pt-tze18")!!).qr!!.moduleDots).isAtLeast(3)
    }

    @Test fun moduleSizeFloorPerDpi() {
        assertThat(LabelPlanner.minModuleDots(RasterFamily.QL_720)).isEqualTo(5)
        assertThat(LabelPlanner.minModuleDots(RasterFamily.PT_560)).isEqualTo(6)
        assertThat(LabelPlanner.minModuleDots(RasterFamily.PT_128)).isEqualTo(3)
    }

    @Test fun dieCutLabelsShrinkTheTextThenDropLinesFromTheEnd() {
        val tiny = BrotherMedias.byId("ql-d17x54")!!
        val p = plan(BrotherModel.QL_820NWB, tiny)
        assertThat(p.canvasWidth).isEqualTo(566)
        assertThat(p.canvasHeight).isEqualTo(165)
        assertThat(LabelPlanner.inBounds(p, FakeMeter)).isTrue()
        // The most important content (title / ID) survives; the optional tail does not.
        assertThat(p.texts.map { it.text }).doesNotContain("Collected from the left bank near the adit, second layer, wet")
        assertThat(p.dropped).isNotEmpty()
    }

    @Test fun longTextIsEllipsisedNotOverflowing() {
        val m = BrotherMedias.byId("ql-d62x29")!!
        val lines = listOf(LabelLine("A very long find name that cannot possibly fit on a single line of this small label stock", LineStyle.TITLE), idLine)
        val p = plan(BrotherModel.QL_820NWB, m, lines)
        assertThat(LabelPlanner.inBounds(p, FakeMeter)).isTrue()
        assertThat(p.texts.any { it.text.endsWith("…") }).isTrue()
    }

    @Test fun wrapAndEllipsize() {
        val w = LabelPlanner.wrap("alpha beta gamma delta", LineStyle.BODY, 10f, 50f, 2, FakeMeter)
        assertThat(w).hasSize(2)
        assertThat(w.last()).endsWith("…")
        assertThat(LabelPlanner.wrap("short", LineStyle.BODY, 10f, 100f, 3, FakeMeter)).containsExactly("short")
        // A word wider than the column is split, never looped on.
        val split = LabelPlanner.wrap("Supercalifragilisticexpialidocious", LineStyle.BODY, 10f, 55f, 5, FakeMeter)
        assertThat(split.size).isAtLeast(2)
        assertThat(split.joinToString("")).isEqualTo("Supercalifragilisticexpialidocious")
        assertThat(LabelPlanner.wrap("", LineStyle.BODY, 10f, 100f, 2, FakeMeter)).isEmpty()
        assertThat(LabelPlanner.ellipsize("abcdef", LineStyle.BODY, 10f, 3.5f * 5.5f, FakeMeter)).isEqualTo("ab…")
    }

    @Test fun squareDieCutStacksAndRoundLabelsTakeTheCodeOnly() {
        val sq = plan(BrotherModel.QL_820NWB, BrotherMedias.byId("ql-d39x48")!!)
        assertThat(sq.arrangement).isEqualTo(LabelArrangement.STACKED)
        assertThat(sq.qr).isNotNull()
        for (t in sq.texts) assertThat(t.baselineY).isGreaterThan((sq.qr!!.y + sq.qr!!.sideDots).toFloat())
        val round = plan(BrotherModel.QL_820NWB, BrotherMedias.byId("ql-r12")!!)
        assertThat(LabelPlanner.inBounds(round, FakeMeter)).isTrue()
        val long29 = plan(BrotherModel.QL_820NWB, BrotherMedias.byId("ql-d29x90")!!)
        assertThat(long29.landscape).isTrue()
    }

    @Test fun rotationToTheHeadImage() {
        val p = plan(BrotherModel.PT_P750W, BrotherMedias.byId("pt-tze24")!!)
        val canvas = BitImage.blank(p.canvasWidth, p.canvasHeight).also { it[0, 0] = true }
        val head = p.toHeadImage(canvas)
        assertThat(head.width).isEqualTo(p.canvasHeight)
        assertThat(head.height).isEqualTo(p.canvasWidth)
        // top-left of the designer's canvas becomes the top-right of the head image (rotate 90 clockwise).
        assertThat(head[head.width - 1, 0]).isTrue()
        assertThat(p.toHeadImage(canvas, rotate180 = true)[0, head.height - 1]).isTrue()
    }
}
