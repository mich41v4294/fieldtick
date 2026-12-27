package app.fieldtick.brother

import java.io.ByteArrayOutputStream

/** TIFF 6.0 section 9 PackBits as Brother describes it ("TIFF compression mode" of the raster references). */
object PackBits {
    /**
     * Compresses one raster line. A run of two or more equal bytes becomes a repeat packet (`257 - n`, byte), the bytes
     * between runs become literal packets (`n - 1`, bytes), exactly like the reference's worked example
     * (`ED 00 FF 22 05 23 BA BF A2 22 2B`). If the result would be longer than the raw line, the reference says the line
     * is sent as one literal packet instead: the raw bytes behind a length byte of `size - 1` (91 bytes for a 90 byte QL
     * line, 71 for a 70 byte PT line).
     */
    fun encode(line: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(line.size + 2)
        var i = 0
        val n = line.size
        var litStart = -1
        fun flushLiteral(end: Int) {
            if (litStart < 0) return
            var s = litStart
            while (s < end) {
                val len = minOf(128, end - s)
                out.write(len - 1)
                out.write(line, s, len)
                s += len
            }
            litStart = -1
        }
        while (i < n) {
            var run = 1
            while (i + run < n && line[i + run] == line[i] && run < 128) run++
            if (run >= 2) {
                flushLiteral(i)
                out.write(257 - run) // two's complement of (run - 1)
                out.write(line[i].toInt())
                i += run
            } else {
                if (litStart < 0) litStart = i
                i++
            }
        }
        flushLiteral(n)
        if (out.size() <= n) return out.toByteArray()
        // Would grow: all-literal packets instead (one packet for lines up to 128 bytes, i.e. 91 / 71 bytes as the references say).
        val lit = ByteArrayOutputStream(n + 2)
        var s = 0
        while (s < n) {
            val len = minOf(128, n - s)
            lit.write(len - 1)
            lit.write(line, s, len)
            s += len
        }
        return lit.toByteArray()
    }

    /** Inverse of [encode], for tests and tools. [expected] is the decompressed size (checked). */
    fun decode(data: ByteArray, expected: Int): ByteArray {
        val out = ByteArrayOutputStream(expected)
        var i = 0
        while (i < data.size && out.size() < expected) {
            val c = data[i++].toInt()
            if (c >= 0) {
                out.write(data, i, c + 1)
                i += c + 1
            } else if (c != -128) {
                val v = data[i++].toInt()
                repeat(1 - c) { out.write(v) }
            }
        }
        require(out.size() == expected) { "decoded ${out.size()} bytes, expected $expected" }
        return out.toByteArray()
    }
}

/** One label to print: the black plane, plus an optional red plane for two-colour QL stock (DK-22251). */
class RasterPage(
    /** Image in head orientation: width = the medium's printable pins, one image row = one raster line. */
    val black: BitImage,
    val red: BitImage? = null,
)

/** Per-job choices. Defaults suit a single label cut off after printing. */
data class PrintOptions(
    val autoCut: Boolean = true,
    /**
     * Cut after every n-th label (`ESC i A n`, 1..255); 0 = not at all (PT; the last label of the job is still fed and cut
     * when [cutAtEnd] is set). A chain job that should be cut only at its end uses the page count (QL) or 0 (PT).
     */
    val cutEvery: Int = 1,
    /** QL: "cut at end" (expanded mode bit 4). PT: feed and cut after the last label (no chain printing). */
    val cutAtEnd: Boolean = true,
    /** PT half-cut (keeps the backing paper so labels stay on the strip). Ignored on QL / when unsupported. */
    val halfCut: Boolean = false,
    /** Feed margin in dots at the family's dpi; null = the family minimum. Die-cut stock always uses 0. */
    val marginDots: Int? = null,
    /** Use TIFF/PackBits row compression when the model supports it. */
    val compress: Boolean = true,
    /** 600 dpi along the feed on QL (360 x 720 on PT P900): the image must then be twice as tall. */
    val highResolution: Boolean = false,
    /** Mirror every raster line across the head (a hardware-orientation escape hatch; normally false). */
    val mirrorAcrossHead: Boolean = false,
)

/** The job cannot be built for this model/media/image; the message is meant for logs, UI uses [BrotherError]. */
class RasterException(message: String) : IllegalArgumentException(message)

/**
 * Builds the byte stream of a print job from Brother's published raster command set (clean-room; see
 * docs/printing/BROTHER.md for the reference list and the points that still need hardware verification).
 */
object RasterEncoder {
    private const val ESC = 0x1B

    /** `ESC i S`: 32-byte status request. */
    fun statusRequest(): ByteArray = byteArrayOf(ESC.toByte(), 'i'.code.toByte(), 'S'.code.toByte())

    /** Invalidate (NUL run) + initialize: leaves the printer in a clean receiving state, also cancels a stuck job. */
    fun reset(family: RasterFamily): ByteArray = ByteArray(family.invalidateBytes) + byteArrayOf(ESC.toByte(), '@'.code.toByte())

    /** Number of raster lines [image] needs for [media] after padding (continuous) / the exact length (die-cut). */
    fun rasterLines(model: BrotherModel, media: BrotherMedia, imageHeight: Int, options: PrintOptions = PrintOptions()): Int {
        val geo = media.geometryFor(model)
        val hi = if (options.highResolution) 2 else 1
        return if (media.isFixedLength) geo.printLengthDots * hi else maxOf(imageHeight, model.family.minLengthDots * hi)
    }

    /** Validates that [page] fits [media] on [model]. Throws [RasterException]. */
    fun validate(model: BrotherModel, media: BrotherMedia, page: RasterPage, options: PrintOptions = PrintOptions()) {
        if (!media.isSupportedBy(model)) throw RasterException("${media.displayName} is not supported by ${model.displayName}")
        val geo = media.geometryFor(model)
        val fam = model.family
        if (page.black.width != geo.printPins) throw RasterException("image is ${page.black.width} dots wide, ${media.displayName} prints ${geo.printPins}")
        val hi = if (options.highResolution) 2 else 1
        if (media.isFixedLength) {
            if (page.black.height != geo.printLengthDots * hi) throw RasterException("image is ${page.black.height} dots long, the label prints ${geo.printLengthDots * hi}")
        } else {
            if (page.black.height > fam.maxLengthDots * hi) throw RasterException("label is too long: ${page.black.height} dots, the printer takes ${fam.maxLengthDots * hi}")
            if (page.black.height < 1) throw RasterException("empty label")
        }
        page.red?.let {
            if (!model.twoColor) throw RasterException("${model.displayName} has no two-colour printing")
            if (it.width != page.black.width || it.height != page.black.height) throw RasterException("red plane size differs from the black plane")
        }
        if (options.highResolution && !(fam == RasterFamily.QL_720 || fam == RasterFamily.QL_1296 || fam == RasterFamily.PT_560)) {
            throw RasterException("${model.displayName} has no high-resolution mode")
        }
    }

    /**
     * One complete job: reset, raster mode, status notifications, then for every page the print information, mode
     * bytes, margin, compression and raster lines, closed by `FF` (more pages follow) or Control-Z (last page).
     */
    fun buildJob(model: BrotherModel, media: BrotherMedia, pages: List<RasterPage>, options: PrintOptions = PrintOptions()): ByteArray {
        require(pages.isNotEmpty()) { "no pages" }
        pages.forEach { validate(model, media, it, options) }
        val fam = model.family
        val out = ByteArrayOutputStream(4096 + fam.invalidateBytes)
        out.write(reset(fam))
        out.write(cmd('i', 'a', 1)) // raster mode
        out.write(cmd('i', '!', 0)) // automatic status notification ON (PT-P900 family defaults to off)
        val compress = options.compress && model.compression
        pages.forEachIndexed { index, page ->
            val last = index == pages.lastIndex
            writePage(out, model, media, page, options, index, last, compress)
        }
        return out.toByteArray()
    }

    private fun writePage(out: ByteArrayOutputStream, model: BrotherModel, media: BrotherMedia, page: RasterPage, o: PrintOptions, index: Int, last: Boolean, compress: Boolean) {
        val fam = model.family
        val geo = media.geometryFor(model)
        val lines = rasterLines(model, media, page.black.height, o)

        // ESC i z: print information.
        val flags = if (fam.isQl) 0x80 or 0x02 or 0x04 or 0x08 else 0x80 or 0x02 or 0x04
        // Page flag: first page 0, middle pages 1; PT additionally wants 2 on the last page (also for a one-page job).
        val pageFlag = when {
            fam.isPt && last -> 2
            index == 0 -> 0
            else -> 1
        }
        out.write(
            byteArrayOf(
                ESC.toByte(), 'i'.code.toByte(), 'z'.code.toByte(),
                flags.toByte(), media.printInfoType.toByte(), media.widthMm.toByte(), (if (fam.isQl) media.lengthMm else 0).toByte(),
                (lines and 0xFF).toByte(), ((lines shr 8) and 0xFF).toByte(), ((lines shr 16) and 0xFF).toByte(), ((lines shr 24) and 0xFF).toByte(),
                pageFlag.toByte(), 0,
            ),
        )

        // ESC i M: various mode (bit "6" 0x40 = auto cut; same bit in the QL (1-based "7bit") and PT (0-based) references).
        out.write(cmd('i', 'M', if (o.autoCut) 0x40 else 0x00))
        // ESC i A: cut after every n-th label (QL: 1..255; PT: 0 = never).
        if (o.autoCut) out.write(cmd('i', 'A', o.cutEvery.coerceIn(if (fam.isPt) 0 else 1, 255)))

        // ESC i K: QL expanded mode / PT advanced mode.
        var k = 0
        if (fam.isQl) {
            if (page.red != null) k = k or 0x01
            if (o.cutAtEnd) k = k or 0x08
            if (o.highResolution) k = k or 0x40
        } else {
            if (o.halfCut && model.halfCut) k = k or 0x04
            if (o.cutAtEnd && last) k = k or 0x08 // 1 = no chain printing: feed + cut after this (last) label
            if (o.highResolution) k = k or 0x40
        }
        out.write(cmd('i', 'K', k))

        // ESC i d: feed margin (die-cut stock takes none; its length offset is built into the stock).
        val margin = if (media.isFixedLength) 0 else (o.marginDots ?: fam.minMarginDots).coerceIn(fam.minMarginDots, fam.maxMarginDots)
        out.write(cmd('i', 'd', margin and 0xFF, (margin shr 8) and 0xFF))

        if (model.compression) out.write(byteArrayOf('M'.code.toByte(), (if (compress) 2 else 0).toByte()))

        val blankRow = ByteArray(fam.rowBytes)
        for (y in 0 until lines) {
            val hasBlack = y < page.black.height
            if (page.red == null) {
                writeRow(out, fam, geo, if (hasBlack) rowBytes(page.black, y, fam, geo, o.mirrorAcrossHead) else blankRow, compress, plane = 0)
            } else {
                // Two-colour: per raster line the black plane (w 01) and then the red plane (w 02).
                writeRow(out, fam, geo, if (hasBlack) rowBytes(page.black, y, fam, geo, o.mirrorAcrossHead) else blankRow, compress, plane = 1)
                writeRow(out, fam, geo, if (hasBlack) rowBytes(page.red, y, fam, geo, o.mirrorAcrossHead) else blankRow, compress, plane = 2)
            }
        }
        out.write(if (last) 0x1A else 0x0C)
    }

    /**
     * Places one image row into a head-width row. Following the reference's figure, byte 0 / pin 0 is on the side of the
     * *right* margin, then come the printable pins and then the *left* margin pins. The image is mirrored inside the
     * printable range so that its left edge lands on the highest printable pin (as the QL-family reference drivers do);
     * [mirror] reverses that again.
     */
    internal fun rowBytes(image: BitImage, y: Int, fam: RasterFamily, geo: MediaGeometry, mirror: Boolean): ByteArray {
        val row = ByteArray(fam.rowBytes)
        for (i in 0 until geo.printPins) {
            val x = if (mirror) i else geo.printPins - 1 - i
            if (image[x, y]) {
                val pin = geo.rightPins + i
                row[pin shr 3] = (row[pin shr 3].toInt() or (0x80 shr (pin and 7))).toByte()
            }
        }
        return row
    }

    private fun writeRow(out: ByteArrayOutputStream, fam: RasterFamily, geo: MediaGeometry, row: ByteArray, compress: Boolean, plane: Int) {
        val blank = row.all { it.toInt() == 0 }
        if (compress && blank && plane == 0) {
            out.write('Z'.code) // zero raster line, valid in compression mode only
            return
        }
        val data = if (compress) PackBits.encode(row) else row
        if (plane == 0) {
            out.write('g'.code)
        } else {
            out.write('w'.code)
            out.write(plane) // 01 = first colour (black), 02 = second colour (red)
        }
        if (fam.twoByteRowLength && plane == 0) {
            out.write(data.size and 0xFF)
            out.write((data.size shr 8) and 0xFF)
        } else if (plane == 0) {
            out.write(0)
            out.write(data.size)
        } else {
            out.write(data.size)
        }
        out.write(data)
    }

    private fun cmd(a: Char, b: Char, vararg params: Int): ByteArray {
        val out = ByteArray(3 + params.size)
        out[0] = ESC.toByte(); out[1] = a.code.toByte(); out[2] = b.code.toByte()
        params.forEachIndexed { i, p -> out[3 + i] = p.toByte() }
        return out
    }
}
