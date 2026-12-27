package app.fieldtick.qr.label

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LabelOutputTest {
    private val labels = List(30) {
        LabelContent(
            uuid = "0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f%02x".format(it),
            name = "Smolinec s autunitem #$it",
            dateText = "12. 7. 2026",
            doseText = "1,84 µSv/h",
            note = "žlutá kůra, u potoka",
        )
    }

    // PdfDocument has no Robolectric implementation (native); PDF page counts and sizes are covered by
    // LabelLayoutTest (the writer paginates with exactly that layout) and checked on a device.

    @Test
    fun bitmapPageSizeFollowsStockAndDpi() {
        val tape = ArrayList<Triple<Int, Int, Int>>()
        val n = LabelOutput.forEachPage(LabelFormat.BROTHER_DK_62, labels.take(2), includeNote = false, startCell = 0, dpi = 300) { i, bmp ->
            tape += Triple(i, bmp.width, bmp.height)
        }
        assertThat(n).isEqualTo(2)
        // 62 x 38 mm at 300 dpi, one page per label.
        assertThat(tape).containsExactly(Triple(0, 732, 449), Triple(1, 732, 449)).inOrder()
        val a4 = ArrayList<Pair<Int, Int>>()
        assertThat(LabelOutput.forEachPage(LabelFormat.A4_3X8, labels, includeNote = true, startCell = 0, dpi = 100) { _, bmp -> a4 += bmp.width to bmp.height })
            .isEqualTo(2)
        assertThat(a4).containsExactly(827 to 1169, 827 to 1169)
    }

    @Test
    fun onlyOnePageIsAliveAtATime() {
        val seen = ArrayList<android.graphics.Bitmap>()
        LabelOutput.forEachPage(LabelFormat.LABEL_50x30, labels.take(5), includeNote = false, startCell = 0, dpi = 100) { _, bmp ->
            // Every earlier page was recycled before the next one was made.
            assertThat(seen.all { it.isRecycled }).isTrue()
            seen += bmp
        }
        assertThat(seen).hasSize(5)
        assertThat(seen.all { it.isRecycled }).isTrue()
    }

    @Test
    fun printAttributesDescribeTheStock() {
        // The sheet is the platform's A4 (same id as the printer's), not a look-alike that would be rescaled.
        val a4 = LabelOutput.printAttributes(LabelFormat.A4_3X8)
        assertThat(a4.mediaSize).isEqualTo(android.print.PrintAttributes.MediaSize.ISO_A4)
        assertThat(a4.mediaSize!!.id).isEqualTo(android.print.PrintAttributes.MediaSize.ISO_A4.id)
        val tape = LabelOutput.printAttributes(LabelFormat.BROTHER_DK_62)
        assertThat(tape.mediaSize!!.isPortrait).isFalse()
        assertThat(tape.mediaSize!!.widthMils).isEqualTo(2441)
        assertThat(tape.mediaSize!!.heightMils).isEqualTo(1496)
        assertThat(tape.mediaSize!!.getLabel(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().packageManager))
            .isEqualTo("62 × 38 mm")
        assertThat(LabelOutput.mediaSize(LabelFormat.LABEL_50x30).isPortrait).isFalse()
    }

    @Test
    fun labelContentKeepsOnlyUuidAndLabelInTheQr() {
        val l = labels[0]
        assertThat(l.qrPayload).isEqualTo("fieldtick://find/${l.uuid}?l=${l.labelId}")
        assertThat(l.qrPayload).doesNotContain("Smolinec")
        assertThat(LabelContent.canLabel("nope")).isFalse()
    }
}
