package app.fieldtick.brother

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Random

/**
 * Golden bytes, hand-computed from Brother's Raster Command References (QL-800/810W/820NWB v1.01, QL-1100/1110NWB/
 * 1115NWB v1.00, PT-P900/P900W/P950NW/P910BT v1.02, PT-E550W/P750W v1.00). Bit numbering: the QL manual counts bits from
 * 1 ("4bit cut at end" = 0x08, "7bit auto cut"/"high resolution" = 0x40, "1bit two-colour" = 0x01), the PT manual gives
 * masks (auto cut 0x40, half cut 0x04, no chain printing 0x08, high resolution 0x40).
 */
class RasterEncoderTest {
    private fun media(id: String) = BrotherMedias.byId(id)!!

    /** Image [w] x [h] with the given black pixels. */
    private fun img(w: Int, h: Int, vararg px: Pair<Int, Int>) = BitImage.blank(w, h).also { i -> px.forEach { (x, y) -> i[x, y] = true } }

    private fun zeros(n: Int) = ByteArray(n)

    @Test fun packBitsMatchesTheReferenceExample() {
        // "1 raster ... Without compression: 00 x20, 22 22, 23 BA BF A2 22 2B / With compression: ED 00 FF 22 05 23 BA BF A2 22 2B"
        val line = ByteArray(20) + bytesOf(0x22, 0x22, 0x23, 0xBA, 0xBF, 0xA2, 0x22, 0x2B)
        assertThat(PackBits.encode(line).hex()).isEqualTo("ED 00 FF 22 05 23 BA BF A2 22 2B")
        assertThat(PackBits.decode(PackBits.encode(line), line.size)).isEqualTo(line)
    }

    @Test fun packBitsFallsBackToOneLiteralPacketWhenItWouldGrow() {
        // The reference: more than 90 (QL) / 70 (PT) compressed bytes -> sent as all different: 91 / 71 bytes.
        val ql = ByteArray(90) { if (it % 2 == 0) 0x55 else 0xAA.toByte() }
        val encQl = PackBits.encode(ql)
        assertThat(encQl.size).isEqualTo(91)
        assertThat(encQl[0].toInt()).isEqualTo(89)
        val pt = ByteArray(70) { if (it % 2 == 0) 0x55 else 0xAA.toByte() }
        assertThat(PackBits.encode(pt).size).isEqualTo(71)
        assertThat(PackBits.decode(PackBits.encode(pt), 70)).isEqualTo(pt)
    }

    @Test fun packBitsEncodesALongRunAsOnePacket() {
        assertThat(PackBits.encode(ByteArray(90)).hex()).isEqualTo("A7 00") // 1 - 90 = -89 = 0xA7
        assertThat(PackBits.encode(ByteArray(162)).hex()).isEqualTo("81 00 DF 00") // 128 run (0x81) + 34 run (257-34 = 223 = 0xDF)
    }

    @Test fun packBitsRoundTripsRandomLines() {
        val rnd = Random(42)
        repeat(500) {
            val n = listOf(16, 70, 90, 162)[rnd.nextInt(4)]
            val line = ByteArray(n) { if (rnd.nextInt(3) == 0) rnd.nextInt(256).toByte() else 0 }
            val enc = PackBits.encode(line)
            assertThat(enc.size).isAtMost(n + 2)
            assertThat(PackBits.decode(enc, n)).isEqualTo(line)
        }
    }

    // ---- placement of pixels in the head row (right margin first) -----------------------------------------------

    @Test fun rowPlacementUsesTheRightMarginSideFirstAndMirrorsTheImage() {
        // 29 mm: left 408, print 306, right 6. Image column 0 -> highest printable pin 6+305 = 311 (byte 38, bit 7 -> 0x01);
        // column 305 -> pin 6 (byte 0, bit 6 -> 0x02). A swapped offset would put them elsewhere (62 mm hides it).
        val m29 = media("ql-c29"); val g29 = m29.geometryFor(BrotherModel.QL_820NWB)
        val row = RasterEncoder.rowBytes(img(306, 1, 0 to 0, 305 to 0), 0, RasterFamily.QL_720, g29, mirror = false)
        assertThat(row.size).isEqualTo(90)
        assertThat(row[38].toInt()).isEqualTo(0x01)
        assertThat(row[0].toInt()).isEqualTo(0x02)
        assertThat(row.count { it.toInt() != 0 }).isEqualTo(2)
        // 12 mm: left 585, print 106, right 29. column 0 -> pin 29+105 = 134 (byte 16, bit 6 -> 0x02); column 105 -> pin 29 (byte 3, bit 5 -> 0x04).
        val g12 = media("ql-c12").geometryFor(BrotherModel.QL_820NWB)
        val row12 = RasterEncoder.rowBytes(img(106, 1, 0 to 0, 105 to 0), 0, RasterFamily.QL_720, g12, mirror = false)
        assertThat(row12[16].toInt()).isEqualTo(0x02)
        assertThat(row12[3].toInt()).isEqualTo(0x04)
        // 62 mm: right margin 12: column 0 -> pin 12+695 = 707 (byte 88, 0x10).
        val g62 = media("ql-c62").geometryFor(BrotherModel.QL_820NWB)
        val row62 = RasterEncoder.rowBytes(img(696, 1, 0 to 0), 0, RasterFamily.QL_720, g62, mirror = false)
        assertThat(row62[88].toInt()).isEqualTo(0x10)
        // Mirror escape hatch: column 0 -> pin 12 (byte 1, 0x08).
        val rowM = RasterEncoder.rowBytes(img(696, 1, 0 to 0), 0, RasterFamily.QL_720, g62, mirror = true)
        assertThat(rowM[1].toInt()).isEqualTo(0x08)
    }

    @Test fun ql1296RowIs162BytesWithItsOwnOffsets() {
        val g = media("ql-c62").geometryFor(BrotherModel.QL_1110NWB) // 544 / 696 / 56 (reference prints 44: sums to 1284)
        assertThat(g).isEqualTo(MediaGeometry(544, 696, 56))
        val row = RasterEncoder.rowBytes(img(696, 1, 0 to 0), 0, RasterFamily.QL_1296, g, mirror = false)
        assertThat(row.size).isEqualTo(162)
        // pin 56 + 695 = 751 -> byte 93, bit 7 -> 0x01
        assertThat(row[93].toInt()).isEqualTo(0x01)
    }

    // ---- whole jobs -------------------------------------------------------------------------------------------

    @Test fun qlContinuousJobUncompressedGolden() {
        val pageImg = img(696, 3, 0 to 0, 695 to 2) // shorter than the 150-line minimum: padded with blank lines
        val job = RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-c62"), listOf(RasterPage(pageImg)), PrintOptions(compress = false))
        val header = ByteArray(400) +
            bytesOf(0x1B, 0x40) + // initialize
            bytesOf(0x1B, 0x69, 0x61, 0x01) + // raster mode
            bytesOf(0x1B, 0x69, 0x21, 0x00) + // status notification on
            bytesOf(0x1B, 0x69, 0x7A, 0x8E, 0x0A, 0x3E, 0x00, 150, 0, 0, 0, 0x00, 0x00) + // print info: continuous 62 mm, 150 lines, first page
            bytesOf(0x1B, 0x69, 0x4D, 0x40) + // auto cut
            bytesOf(0x1B, 0x69, 0x41, 0x01) + // cut every label
            bytesOf(0x1B, 0x69, 0x4B, 0x08) + // cut at end
            bytesOf(0x1B, 0x69, 0x64, 35, 0) + // 35 dot margin (3 mm)
            bytesOf(0x4D, 0x00) // no compression
        assertThat(job.copyOfRange(0, header.size).hex()).isEqualTo(header.hex())
        // Raster lines: g 00 5A + 90 bytes each = 93 bytes, 150 of them, then Control-Z.
        val rows = job.copyOfRange(header.size, job.size)
        assertThat(rows.size).isEqualTo(150 * 93 + 1)
        assertThat(rows.last().toInt()).isEqualTo(0x1A)
        assertThat(rows.copyOfRange(0, 3).hex()).isEqualTo("67 00 5A")
        // line 0: column 0 -> pin 707 -> byte 88 -> 0x10
        val line0 = rows.copyOfRange(3, 93)
        assertThat(line0[88].toInt()).isEqualTo(0x10)
        assertThat(line0.count { it.toInt() != 0 }).isEqualTo(1)
        // line 2: column 695 -> pin 12 -> byte 1, bit 4 -> 0x08
        val line2 = rows.copyOfRange(2 * 93 + 3, 3 * 93)
        assertThat(line2[1].toInt()).isEqualTo(0x08)
        // line 3 is blank padding
        assertThat(rows.copyOfRange(3 * 93 + 3, 4 * 93).all { it.toInt() == 0 }).isTrue()
    }

    @Test fun qlDieCutUsesZeroMarginAndExactLength() {
        // 29 x 90 mm: 306 printable dots wide, 991 long (0x03DF); margin must be 0; page flag 0.
        val job = RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-d29x90"), listOf(RasterPage(BitImage.blank(306, 991))), PrintOptions(compress = false))
        val i = job.indexOfSubArray(bytesOf(0x1B, 0x69, 0x7A))
        assertThat(job.copyOfRange(i, i + 13).hex()).isEqualTo("1B 69 7A 8E 0B 1D 5A DF 03 00 00 00 00")
        val d = job.indexOfSubArray(bytesOf(0x1B, 0x69, 0x64))
        assertThat(job.copyOfRange(d, d + 5).hex()).isEqualTo("1B 69 64 00 00")
        assertThat(job.size).isEqualTo(400 + 2 + 4 + 4 + 13 + 4 + 4 + 4 + 5 + 2 + 991 * 93 + 1)
        // A label of the wrong length is refused, not silently stretched.
        assertThrows(RasterException::class.java) { RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-d29x90"), listOf(RasterPage(BitImage.blank(306, 990)))) }
    }

    @Test fun compressionUsesPackBitsAndZeroRasterLines() {
        val image = img(696, 3, 0 to 1)
        val job = RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-c62"), listOf(RasterPage(image)), PrintOptions(compress = true))
        val m = job.indexOfSubArray(bytesOf(0x4D, 0x02))
        assertThat(m).isGreaterThan(0)
        val rows = job.copyOfRange(m + 2, job.size)
        assertThat(rows[0].toInt()).isEqualTo(0x5A) // blank line 0 -> 'Z'
        // line 1: bytes 0..87 zero (88 -> run), byte 88 = 0x10, bytes 89 zero (89 is 1 byte, literal 0x10 0x00 together)
        // PackBits: 88 zeros = repeat packet (257-88 = 169 = 0xA9, 00), then literal [10, 00] = 01 10 00
        assertThat(rows.copyOfRange(1, 1 + 8).hex()).isEqualTo("67 00 05 A9 00 01 10 00")
    }

    @Test fun modelsWithoutCompressionDoNotGetTheCommand() {
        // PT-P750W (128 pins): no M command, 16 byte rows with 2-byte length: g 10 00 + 16 bytes.
        val job = RasterEncoder.buildJob(BrotherModel.PT_P750W, media("pt-tze24"), listOf(RasterPage(BitImage.blank(128, 31))), PrintOptions(compress = true))
        assertThat(job.indexOfSubArray(bytesOf(0x4D, 0x02))).isEqualTo(-1)
        assertThat(job.indexOfSubArray(bytesOf(0x4D, 0x00))).isEqualTo(-1)
        val g = job.indexOfSubArray(bytesOf(0x67, 0x10, 0x00))
        assertThat(g).isGreaterThan(0)
        assertThat(job.size - g).isEqualTo(31 * 19 + 1)
    }

    @Test fun ptP900JobGolden() {
        val image = img(320, 57, 0 to 0)
        val job = RasterEncoder.buildJob(BrotherModel.PT_P900W, media("pt-tze24"), listOf(RasterPage(image)), PrintOptions(compress = false))
        val header = ByteArray(200) +
            bytesOf(0x1B, 0x40, 0x1B, 0x69, 0x61, 0x01, 0x1B, 0x69, 0x21, 0x00) +
            // print info: flags 0x86, type 00 (laminated), width 24 = 0x18, length 0, 57 lines, last (=only) page flag 2
            bytesOf(0x1B, 0x69, 0x7A, 0x86, 0x00, 0x18, 0x00, 57, 0, 0, 0, 0x02, 0x00) +
            bytesOf(0x1B, 0x69, 0x4D, 0x40) + // auto cut
            bytesOf(0x1B, 0x69, 0x41, 0x01) +
            bytesOf(0x1B, 0x69, 0x4B, 0x08) + // no chain printing: feed + cut after the last label
            bytesOf(0x1B, 0x69, 0x64, 14, 0) + // 14 dot minimum margin
            bytesOf(0x4D, 0x00)
        assertThat(job.copyOfRange(0, header.size).hex()).isEqualTo(header.hex())
        val rows = job.copyOfRange(header.size, job.size)
        assertThat(rows.size).isEqualTo(57 * 73 + 1) // g 46 00 + 70 bytes
        assertThat(rows.copyOfRange(0, 3).hex()).isEqualTo("67 46 00")
        // 24 mm on 560 pins: left 112, print 320, right 128. Column 0 -> pin 128 + 319 = 447 (byte 55, bit 7 -> 0x01).
        assertThat(rows[3 + 55].toInt()).isEqualTo(0x01)
    }

    @Test fun ptChainPrintingOnlyEndsTheLastPageAndHalfCutNeedsSupport() {
        val pages = List(3) { RasterPage(BitImage.blank(128, 31)) }
        val job = RasterEncoder.buildJob(BrotherModel.PT_P750W, media("pt-tze24"), pages, PrintOptions(halfCut = true, compress = false))
        val ks = job.allIndexes(bytesOf(0x1B, 0x69, 0x4B)).map { job[it + 3].toInt() }
        assertThat(ks).containsExactly(0x04, 0x04, 0x0C).inOrder() // half cut on every page, no-chain bit only on the last
        val infos = job.allIndexes(bytesOf(0x1B, 0x69, 0x7A)).map { job[it + 11].toInt() }
        assertThat(infos).containsExactly(0, 1, 2).inOrder()
        // FF between pages, Control-Z at the end
        assertThat(job.count { it.toInt() == 0x0C }).isAtLeast(2)
        assertThat(job.last().toInt()).isEqualTo(0x1A)
        // QL ignores half cut.
        val ql = RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-c62"), listOf(RasterPage(BitImage.blank(696, 150))), PrintOptions(halfCut = true, compress = false))
        assertThat(ql[ql.indexOfSubArray(bytesOf(0x1B, 0x69, 0x4B)) + 3].toInt()).isEqualTo(0x08)
    }

    @Test fun qlMultiPageFlagsAndSeparators() {
        val pages = List(2) { RasterPage(BitImage.blank(696, 150)) }
        val job = RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-c62"), pages, PrintOptions(compress = false))
        val infos = job.allIndexes(bytesOf(0x1B, 0x69, 0x7A)).map { job[it + 11].toInt() }
        assertThat(infos).containsExactly(0, 1).inOrder()
        assertThat(job.last().toInt()).isEqualTo(0x1A)
        val firstEnd = job.indexOfSubArray(bytesOf(0x1B, 0x69, 0x7A), 500)
        assertThat(job[firstEnd - 1].toInt()).isEqualTo(0x0C)
    }

    @Test fun chainJobCutModes() {
        val m = media("ql-c62")
        val pages = List(4) { RasterPage(BitImage.blank(696, 150).also { i -> i[0, it] = true }) }
        fun cutBytes(job: ByteArray) = job.allIndexes(bytesOf(0x1B, 0x69, 0x41)).map { job[it + 3].toInt() }
        // Cut after each label: ESC i A 01 on every page, one job, FF between pages and Control-Z at the very end.
        val each = RasterEncoder.buildJob(BrotherModel.QL_820NWB, m, pages, PrintOptions(compress = false))
        assertThat(cutBytes(each)).containsExactly(1, 1, 1, 1)
        assertThat(each.allIndexes(bytesOf(0x1B, 0x40)).size).isEqualTo(1) // one initialize: a single job, not four
        assertThat(each.count { it.toInt() == 0x1A } ).isAtLeast(1)
        assertThat(each.last().toInt()).isEqualTo(0x1A)
        // Cut at the end only: the cut interval is the page count.
        val end = RasterEncoder.buildJob(BrotherModel.QL_820NWB, m, pages, PrintOptions(compress = false, cutEvery = 4))
        assertThat(cutBytes(end)).containsExactly(4, 4, 4, 4)
        // PT: chain printing, cut only after the last label (no-chain bit on the last page only); half cut on every page.
        val pt = List(3) { RasterPage(BitImage.blank(128, 31)) }
        val ptEnd = RasterEncoder.buildJob(BrotherModel.PT_P750W, media("pt-tze24"), pt, PrintOptions(compress = false, cutEvery = 0, halfCut = true))
        assertThat(cutBytes(ptEnd)).containsExactly(0, 0, 0)
        assertThat(ptEnd.allIndexes(bytesOf(0x1B, 0x69, 0x4B)).map { ptEnd[it + 3].toInt() }).containsExactly(0x04, 0x04, 0x0C).inOrder()
        // Copies of one label are simply the same page repeated: 3 identical raster blocks.
        val copies = RasterEncoder.buildJob(BrotherModel.QL_820NWB, m, List(3) { pages[0] }, PrintOptions(compress = false))
        assertThat(copies.allIndexes(bytesOf(0x1B, 0x69, 0x7A)).size).isEqualTo(3)
    }

    @Test fun twoColourInterleavesBlackAndRedPlanes() {
        val black = img(696, 150, 0 to 0)
        val red = img(696, 150, 695 to 0)
        val job = RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-c62"), listOf(RasterPage(black, red)), PrintOptions(compress = false))
        val k = job.indexOfSubArray(bytesOf(0x1B, 0x69, 0x4B))
        assertThat(job[k + 3].toInt()).isEqualTo(0x09) // two-colour + cut at end
        val m = job.indexOfSubArray(bytesOf(0x4D, 0x00)) + 2
        assertThat(job.copyOfRange(m, m + 3).hex()).isEqualTo("77 01 5A")
        assertThat(job.copyOfRange(m + 93, m + 96).hex()).isEqualTo("77 02 5A")
        assertThat(job[m + 3 + 88].toInt()).isEqualTo(0x10) // black column 0
        assertThat(job[m + 93 + 3 + 1].toInt()).isEqualTo(0x08) // red column 695 -> pin 12
        assertThrows(RasterException::class.java) { RasterEncoder.buildJob(BrotherModel.QL_1110NWB, media("ql-c62"), listOf(RasterPage(BitImage.blank(696, 301), BitImage.blank(696, 301)))) }
    }

    @Test fun highResolutionDoublesTheLinesAndSetsItsBit() {
        val job = RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-c62"), listOf(RasterPage(BitImage.blank(696, 300))), PrintOptions(highResolution = true, compress = false))
        val i = job.indexOfSubArray(bytesOf(0x1B, 0x69, 0x7A))
        assertThat((job[i + 7].toInt() and 0xFF) or ((job[i + 8].toInt() and 0xFF) shl 8)).isEqualTo(300) // lines as given (>= 2 x 150 minimum)
        assertThat(job[job.indexOfSubArray(bytesOf(0x1B, 0x69, 0x4B)) + 3].toInt()).isEqualTo(0x48)
        assertThrows(RasterException::class.java) { RasterEncoder.buildJob(BrotherModel.PT_P750W, media("pt-tze24"), listOf(RasterPage(BitImage.blank(128, 31))), PrintOptions(highResolution = true)) }
    }

    @Test fun invalidJobsAreRejected() {
        assertThrows(RasterException::class.java) { RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-c62"), listOf(RasterPage(BitImage.blank(600, 150)))) } // wrong width
        assertThrows(RasterException::class.java) { RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-c102"), listOf(RasterPage(BitImage.blank(1164, 400)))) } // 102 mm needs a QL-11xx
        assertThrows(RasterException::class.java) { RasterEncoder.buildJob(BrotherModel.QL_1115NWB, media("ql-c103"), listOf(RasterPage(BitImage.blank(1200, 400)))) } // 1115NWB: no 103 mm
        assertThrows(RasterException::class.java) { RasterEncoder.buildJob(BrotherModel.PT_P750W, media("pt-tze36"), listOf(RasterPage(BitImage.blank(454, 40)))) } // 36 mm is not for a 128 pin head
        assertThrows(IllegalArgumentException::class.java) { RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-c62"), emptyList()) }
    }

    @Test fun marginIsClampedToTheFamilyRange() {
        val j = RasterEncoder.buildJob(BrotherModel.QL_820NWB, media("ql-c62"), listOf(RasterPage(BitImage.blank(696, 150))), PrintOptions(marginDots = 5000, compress = false))
        val d = j.indexOfSubArray(bytesOf(0x1B, 0x69, 0x64))
        assertThat(j.copyOfRange(d + 3, d + 5).hex()).isEqualTo("DC 05") // 1500
    }

    @Test fun statusRequestAndReset() {
        assertThat(RasterEncoder.statusRequest().hex()).isEqualTo("1B 69 53")
        assertThat(RasterEncoder.reset(RasterFamily.PT_128).size).isEqualTo(102)
        assertThat(RasterEncoder.reset(RasterFamily.QL_1296).size).isEqualTo(402)
    }

    private fun ByteArray.indexOfSubArray(sub: ByteArray, from: Int = 0): Int = allIndexes(sub).firstOrNull { it >= from } ?: -1

    private fun ByteArray.allIndexes(sub: ByteArray): List<Int> {
        val out = ArrayList<Int>()
        outer@ for (i in 0..size - sub.size) {
            for (j in sub.indices) if (this[i + j] != sub[j]) continue@outer
            out += i
        }
        return out
    }
}
