package app.fieldtick.qr.label

import android.graphics.Color
import app.fieldtick.brother.BitImage
import app.fieldtick.brother.BrotherMedias
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LineStyle
import app.fieldtick.brother.RasterEncoder
import app.fieldtick.brother.RasterPage
import app.fieldtick.qr.QrDecoder
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * Real text rendering (native graphics) into the 1-bit printer image: checks that nothing is clipped at the edge of
 * the printable area, that the QR code in the printed bitmap still decodes, and that the preview is the same image.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrotherLabelRendererTest {
    private val label = LabelContent(
        uuid = "0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f01",
        name = "Žlutý smolinec s autunitem, odval č. 3",
        dateText = "12. 7. 2026 14:35",
        doseText = "1,84 µSv/h",
        note = "žlutá kůra, u potoka",
        person = "Alex N.",
        locationText = "50.3712 N, 12.8590 E",
        chainText = "U-238 (indikativně)",
    )

    private fun luma(img: BitImage) = ByteArray(img.width * img.height) { if (img[it % img.width, it / img.width]) 0 else 255.toByte() }

    private fun decode(img: BitImage, scale: Int = 1): String? {
        // Upscale a little: zxing wants a few pixels per module.
        val big = BitImage.blank(img.width * scale, img.height * scale)
        for (y in 0 until img.height) for (x in 0 until img.width) if (img[x, y]) for (dy in 0 until scale) for (dx in 0 until scale) big[x * scale + dx, y * scale + dy] = true
        return QrDecoder.decode(luma(big), big.width, big.height)
    }

    @Test fun everyModelAndMediumRendersInsideThePrintableAreaAndTheCodeStillDecodes() {
        var withQr = 0
        for (model in BrotherModel.entries) for (media in BrotherMedias.forModel(model)) {
            val r = BrotherLabelRenderer.render(model, media, label)
            val name = "${model.displayName} ${media.id}"
            val geo = media.geometryFor(model)
            assertThat(r.head.width).isEqualTo(geo.printPins)
            val ink = r.canvas.inkBounds()
            assertWithMessage("$name ink").that(ink).isNotNull()
            // At least one dot of white all round: nothing is cut off at the edge of the printable area.
            assertWithMessage("$name left").that(ink!![0]).isAtLeast(1)
            assertWithMessage("$name top").that(ink[1]).isAtLeast(1)
            assertWithMessage("$name right").that(ink[2]).isAtMost(r.canvas.width - 2)
            assertWithMessage("$name bottom").that(ink[3]).isAtMost(r.canvas.height - 2)
            // The head image goes through the encoder's validation (padded to the minimum length on continuous stock).
            val padded = if (media.isFixedLength) r.head else r.head.padBottom(maxOf(r.head.height, model.family.minLengthDots))
            RasterEncoder.validate(model, media, RasterPage(padded))
            if (r.plan.qr != null) {
                withQr++
                assertWithMessage("$name decode").that(decode(r.canvas, scale = 2)).isEqualTo(label.qrPayload)
            } else {
                assertThat(r.plan.texts.any { it.style == LineStyle.ID }).isTrue()
            }
        }
        assertThat(withQr).isGreaterThan(40)
    }

    @Test fun portraitRollPrintsTheCodeSmallOnTheLeft() {
        val r = BrotherLabelRenderer.render(BrotherModel.QL_820NWB, BrotherMedias.byId("ql-c62")!!, label)
        assertThat(r.plan.landscape).isFalse()
        assertThat(r.head.width).isEqualTo(696)
        // The head image is the canvas itself; the left 20 mm hold the code, the rest the details (ink on both sides).
        val qr = r.plan.qr!!
        val leftInk = (0 until r.canvas.height).any { y -> (0 until qr.x + qr.sideDots).any { x -> r.canvas[x, y] } }
        val rightInk = (qr.x + qr.sideDots + 20 until r.canvas.width).any { x -> (0 until r.canvas.height).any { y -> r.canvas[x, y] } }
        assertThat(leftInk).isTrue()
        assertThat(rightInk).isTrue()
        // Decodes from the rotated head image too (no rotation on a wide roll).
        assertThat(decode(r.head, scale = 2)).isEqualTo(label.qrPayload)
    }

    @Test fun narrowTapeIsRotatedForTheFeedDirection() {
        val r = BrotherLabelRenderer.render(BrotherModel.PT_P910BT, BrotherMedias.byId("pt-tze24")!!, label)
        assertThat(r.plan.landscape).isTrue()
        assertThat(r.canvas.height).isEqualTo(320)
        assertThat(r.head.width).isEqualTo(320)
        assertThat(r.head.height).isEqualTo(r.canvas.width)
        assertThat(r.head.blackCount()).isEqualTo(r.canvas.blackCount())
        // Rotating the head image back gives the designer's canvas.
        val back = r.head.rotate90Clockwise().rotate90Clockwise().rotate90Clockwise()
        assertThat(back).isEqualTo(r.canvas)
    }

    @Test fun cellLabelsFollowTheSameAlignmentRule() {
        // 50 x 30 mm, 62 x 38 mm and a 63.5 x 33.9 mm sheet cell at 300 dpi: QR top == cap top of the first line within 1 px.
        for ((wmm, hmm) in listOf(50.0 to 30.0, 62.0 to 38.0, 63.5 to 33.9, 62.0 to 29.0)) {
            val w = Math.round(wmm * 300 / 25.4).toInt()
            val h = Math.round(hmm * 300 / 25.4).toInt()
            val (plan, _) = BrotherLabelRenderer.planCell(label, w, h, 300)
            val first = plan.texts.first()
            val meter = BrotherLabelRenderer.PaintMeter()
            assertThat(Math.abs(first.baselineY - meter.capHeight(first.style, first.sizeDots) - plan.qr!!.y)).isAtMost(1f)
            assertThat(plan.canvasWidth).isEqualTo(w)
            assertThat(plan.canvasHeight).isEqualTo(h)
        }
    }

    @Test fun diacriticsAreRenderedNotBlank() {
        val plain = BrotherLabelRenderer.render(BrotherModel.QL_820NWB, BrotherMedias.byId("ql-c62")!!, label.copy(name = "Zluty smolinec", dateText = "", doseText = "", note = "", person = "", locationText = "", chainText = ""))
        val accent = BrotherLabelRenderer.render(BrotherModel.QL_820NWB, BrotherMedias.byId("ql-c62")!!, label.copy(name = "Žlutý smolinec", dateText = "", doseText = "", note = "", person = "", locationText = "", chainText = ""))
        // The caron / acute marks add ink above the letters.
        assertThat(accent.canvas.blackCount()).isGreaterThan(plain.canvas.blackCount())
    }

    @Test fun contentTogglesChangeTheLinesAndLocationIsOffByDefault() {
        assertThat(LabelFields.DEFAULT.location).isFalse()
        assertThat(LabelFields.DEFAULT.person).isFalse()
        val bare = LabelContent(uuid = label.uuid, name = "Quartz", dateText = "", doseText = "")
        assertThat(BrotherLabelRenderer.linesOf(bare).map { it.style }).containsExactly(LineStyle.TITLE, LineStyle.ID).inOrder()
        assertThat(BrotherLabelRenderer.linesOf(bare.copy(showId = false)).map { it.text }).containsExactly("Quartz")
        val full = BrotherLabelRenderer.linesOf(label).map { it.text }
        assertThat(full).containsAtLeast("Alex N.", "50.3712 N, 12.8590 E", "U-238 (indikativně)", "1,84 µSv/h", "12. 7. 2026 14:35")
        // The QR code itself never carries anything but the find link.
        assertThat(label.qrPayload).startsWith("fieldtick://find/")
        assertThat(label.qrPayload).doesNotContain("50.37")
        for (f in listOf(LabelFields.DEFAULT, LabelFields(person = true, location = true, chain = true, note = true), LabelFields(id = false, name = false, time = false, dose = false))) {
            assertThat(LabelFields.fromMask(f.toMask())).isEqualTo(f)
        }
    }

    @Test fun previewBitmapIsTheSamePixels() {
        val r = BrotherLabelRenderer.render(BrotherModel.QL_820NWB, BrotherMedias.byId("ql-d62x29")!!, label)
        val bmp = BrotherLabelRenderer.toBitmap(r.canvas)
        assertThat(bmp.width).isEqualTo(r.canvas.width)
        var mismatches = 0
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            if ((bmp.getPixel(x, y) == Color.BLACK) != r.canvas[x, y]) mismatches++
        }
        assertThat(mismatches).isEqualTo(0)
        val x2 = BrotherLabelRenderer.toBitmap(r.canvas, 2)
        assertThat(x2.width).isEqualTo(r.canvas.width * 2)
    }
}
