package app.fieldtick.export

/**
 * Byte-level JPEG helpers for photos in trip files. A trip photo must never carry the sender's EXIF (GPS of the
 * camera, device model, timestamps), XMP, IPTC or comments: the find's position lives in `finds.geojson` and is
 * the only location a trip reveals. [stripMetadata] removes those segments without re-encoding the image; the
 * app additionally downscales through a `Bitmap`, which drops them too, so this is defence in depth - and it is
 * what the importer applies to photos it receives from other people.
 */
object TripJpeg {
    /** What [inspect] found out about a JPEG. */
    data class Info(val width: Int, val height: Int)

    private const val SOI = 0xD8
    private const val EOI = 0xD9
    private const val SOS = 0xDA
    private const val APP0 = 0xE0
    private const val APP2 = 0xE2
    private val ICC = "ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII)

    /** True when [b] starts with the JPEG start-of-image marker followed by another marker. */
    fun isJpeg(b: ByteArray): Boolean =
        b.size >= 4 && (b[0].toInt() and 0xFF) == 0xFF && (b[1].toInt() and 0xFF) == SOI && (b[2].toInt() and 0xFF) == 0xFF

    /**
     * Returns [jpeg] without APP1..APP15 (except an ICC profile in APP2), COM and JFXX segments, or `null` when it
     * is not a well-formed JPEG header chain (so the caller can skip the photo).
     */
    fun stripMetadata(jpeg: ByteArray): ByteArray? {
        if (!isJpeg(jpeg)) return null
        val out = java.io.ByteArrayOutputStream(jpeg.size)
        out.write(0xFF); out.write(SOI)
        var i = 2
        while (i < jpeg.size) {
            // Find the next marker (skip fill bytes).
            if ((jpeg[i].toInt() and 0xFF) != 0xFF) return null
            while (i < jpeg.size && (jpeg[i].toInt() and 0xFF) == 0xFF) i++
            if (i >= jpeg.size) return null
            val marker = jpeg[i].toInt() and 0xFF
            i++
            if (marker == EOI) {
                out.write(0xFF); out.write(EOI)
                return out.toByteArray()
            }
            // Standalone markers (RSTn, TEM) carry no length.
            if (marker == 0x01 || marker in 0xD0..0xD7) {
                out.write(0xFF); out.write(marker)
                continue
            }
            if (i + 2 > jpeg.size) return null
            val len = ((jpeg[i].toInt() and 0xFF) shl 8) or (jpeg[i + 1].toInt() and 0xFF)
            if (len < 2 || i + len > jpeg.size) return null
            val keep = when {
                marker == APP0 -> !isJfxx(jpeg, i + 2, len - 2)
                marker == APP2 -> startsWith(jpeg, i + 2, len - 2, ICC)
                marker in 0xE1..0xEF -> false
                marker == 0xFE -> false // COM
                else -> true
            }
            if (marker == SOS) {
                // Entropy-coded data follows the header up to EOI: copy the rest verbatim.
                out.write(0xFF); out.write(marker)
                out.write(jpeg, i, jpeg.size - i)
                return out.toByteArray()
            }
            if (keep) {
                out.write(0xFF); out.write(marker)
                out.write(jpeg, i, len)
            }
            i += len
        }
        return null
    }

    /** Image size from the first start-of-frame marker, or `null` if the header chain is malformed. */
    fun inspect(jpeg: ByteArray): Info? {
        if (!isJpeg(jpeg)) return null
        var i = 2
        while (i < jpeg.size) {
            if ((jpeg[i].toInt() and 0xFF) != 0xFF) return null
            while (i < jpeg.size && (jpeg[i].toInt() and 0xFF) == 0xFF) i++
            if (i >= jpeg.size) return null
            val marker = jpeg[i].toInt() and 0xFF
            i++
            if (marker == EOI || marker == SOS) return null
            if (marker == 0x01 || marker in 0xD0..0xD7) continue
            if (i + 2 > jpeg.size) return null
            val len = ((jpeg[i].toInt() and 0xFF) shl 8) or (jpeg[i + 1].toInt() and 0xFF)
            if (len < 2 || i + len > jpeg.size) return null
            val isSof = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isSof) {
                if (len < 8) return null
                val h = ((jpeg[i + 3].toInt() and 0xFF) shl 8) or (jpeg[i + 4].toInt() and 0xFF)
                val w = ((jpeg[i + 5].toInt() and 0xFF) shl 8) or (jpeg[i + 6].toInt() and 0xFF)
                return if (w > 0 && h > 0) Info(w, h) else null
            }
            i += len
        }
        return null
    }

    /** True when the (stripped or not) JPEG still holds an Exif / XMP / GPS marker. Used by tests and the importer. */
    fun hasMetadata(jpeg: ByteArray): Boolean {
        val needles = listOf("Exif\u0000", "http://ns.adobe.com/xap", "GPS")
        val text = String(jpeg, Charsets.ISO_8859_1)
        return needles.any { text.contains(it) }
    }

    private fun isJfxx(b: ByteArray, off: Int, len: Int) = startsWith(b, off, len, "JFXX\u0000".toByteArray(Charsets.US_ASCII))

    private fun startsWith(b: ByteArray, off: Int, len: Int, prefix: ByteArray): Boolean {
        if (len < prefix.size) return false
        for (k in prefix.indices) if (b[off + k] != prefix[k]) return false
        return true
    }
}
