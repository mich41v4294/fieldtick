package app.fieldtick.tools.capture

import app.fieldtick.detector.framing.Checksums

data class LengthFieldGuess(val offset: Int, val size: Int, val littleEndian: Boolean, val adjust: Int, val hitRatio: Double) {
    /** Frame size = offset + size + value + adjust (the `LengthFieldFramer` convention). */
    val description: String get() = "length u${size * 8} ${if (littleEndian) "LE" else "BE"} at byte $offset, frame = ${offset + size} + value ${if (adjust >= 0) "+" else "-"} ${kotlin.math.abs(adjust)}"
}

data class ChecksumGuess(val kind: String, val size: Int, val littleEndian: Boolean, val from: Int, val hitRatio: Double) {
    val description: String get() = "$kind (${size} B${if (size > 1) if (littleEndian) " LE" else " BE" else ""}) over bytes $from..end-$size at the end"
}

/** What the statistics say about one inbound channel. Every field is a guess to verify against the datasheet. */
data class FrameAnalysis(
    val channel: String,
    val frameCount: Int,
    val minLength: Int,
    val maxLength: Int,
    /** All frames have this length (null when lengths vary). */
    val fixedLength: Int?,
    val sync: ByteArray,
    /** Terminator bytes for text protocols (`\n` or `\r\n`), null when the frames do not look line based. */
    val delimiter: ByteArray?,
    val printableRatio: Double,
    val length: LengthFieldGuess?,
    val checksums: List<ChecksumGuess>,
    val notes: List<String>,
) {
    val textLike: Boolean get() = delimiter != null && printableRatio >= 0.9
}

/** Statistical frame-boundary guesses: sync bytes, delimiter, length field, checksum candidates. */
object FrameAnalyzer {
    private const val MIN_FRAMES = 3

    /** [frames] are inbound payloads of one channel in order. Frames the redactor touched must be excluded by the caller. */
    fun analyze(channel: String, frames: List<ByteArray>): FrameAnalysis {
        val notes = ArrayList<String>()
        val fs = frames.filter { it.isNotEmpty() }
        if (fs.size < MIN_FRAMES) {
            return FrameAnalysis(channel, fs.size, fs.minOfOrNull { it.size } ?: 0, fs.maxOfOrNull { it.size } ?: 0, null, ByteArray(0), null, 0.0, null, emptyList(),
                listOf("only ${fs.size} usable frames: capture more data (at least $MIN_FRAMES) before trusting any guess"))
        }
        val lens = fs.map { it.size }
        val minLen = lens.min(); val maxLen = lens.max()
        val fixed = if (lens.distinct().size == 1) minLen else null
        val printable = fs.sumOf { f -> f.count { it.toInt() in 0x20..0x7E || it.toInt() == 0x0A || it.toInt() == 0x0D || it.toInt() == 0x09 } }.toDouble() / fs.sumOf { it.size }

        val delimiter = detectDelimiter(fs)
        val sync = if (delimiter != null) ByteArray(0) else detectSync(fs)
        val length = if (fixed == null && delimiter == null) detectLength(fs, sync.size) else null
        val checksums = if (delimiter == null) detectChecksums(fs, sync.size) else emptyList()

        if (delimiter != null) notes += "frames end with ${if (delimiter.size == 2) "CR LF" else if (delimiter[0] == 0x0A.toByte()) "LF" else "CR"}: text/line protocol, use DelimiterFramer"
        if (sync.isNotEmpty()) notes += "${(sync.size)} common leading byte(s): ${sync.joinToString(" ") { "%02X".format(it) }}"
        if (fixed != null && delimiter == null) notes += "all frames are $fixed bytes: fixed-length frames"
        if (fixed == null && length == null && delimiter == null) notes += "variable length without a recognisable length field: boundaries may follow a type table or notification limits"
        // Single notifications are not necessarily frames: a stream split across notifications looks like noise.
        if (fixed == null && length == null && delimiter == null && sync.isEmpty()) notes += "no sync, delimiter or length field found: the data may be a continuous stream split by the MTU"
        return FrameAnalysis(channel, fs.size, minLen, maxLen, fixed, sync, delimiter, printable, length, checksums, notes)
    }

    private fun detectDelimiter(fs: List<ByteArray>): ByteArray? {
        val crlf = fs.count { it.size >= 2 && it[it.size - 2] == 0x0D.toByte() && it.last() == 0x0A.toByte() }
        if (crlf >= fs.size * 0.8) return byteArrayOf(0x0D, 0x0A)
        val lf = fs.count { it.last() == 0x0A.toByte() }
        if (lf >= fs.size * 0.8) return byteArrayOf(0x0A)
        val cr = fs.count { it.last() == 0x0D.toByte() }
        if (cr >= fs.size * 0.8) return byteArrayOf(0x0D)
        return null
    }

    private fun detectSync(fs: List<ByteArray>): ByteArray {
        var candidates = fs
        val out = ArrayList<Byte>()
        for (pos in 0 until 4) {
            val withPos = candidates.filter { it.size > pos }
            if (withPos.isEmpty()) break
            val (value, count) = withPos.groupingBy { it[pos] }.eachCount().maxByOrNull { it.value } ?: break
            if (count < fs.size * 0.8) break
            out += value
            candidates = withPos.filter { it[pos] == value }
        }
        // A one-byte "sync" that is also the most common length/type value is weak; keep it, the notes tell the reader.
        return out.toByteArray()
    }

    private fun detectLength(fs: List<ByteArray>, syncLen: Int): LengthFieldGuess? {
        var best: LengthFieldGuess? = null
        val minLen = fs.minOf { it.size }
        for (size in 1..2) for (le in listOf(true, false)) {
            if (size == 1 && !le) continue
            for (off in syncLen..minOf(8, minLen - size)) {
                val adjusts = HashMap<Int, Int>()
                val values = HashSet<Int>()
                var n = 0
                for (f in fs) {
                    if (f.size < off + size) continue
                    var v = 0
                    for (k in 0 until size) v = v or ((f[off + (if (le) k else size - 1 - k)].toInt() and 0xFF) shl (8 * k))
                    adjusts.merge(f.size - off - size - v, 1, Int::plus)
                    values += v
                    n++
                }
                if (n == 0 || values.size < 2) continue
                val (adj, hits) = adjusts.maxByOrNull { it.value } ?: continue
                val ratio = hits.toDouble() / fs.size
                if (ratio >= 0.9 && adj in -16..16 && (best == null || ratio > best.hitRatio || (ratio == best.hitRatio && off < best.offset))) {
                    best = LengthFieldGuess(off, size, le, adj, ratio)
                }
            }
        }
        return best
    }

    private class Algo(val name: String, val size: Int, val compute: (ByteArray, Int, Int) -> Int)

    private val ALGOS = listOf(
        Algo("sum8", 1) { b, f, t -> Checksums.sum8(b, f, t) and 0xFF },
        Algo("sum8-negated", 1) { b, f, t -> (-Checksums.sum8(b, f, t)) and 0xFF },
        Algo("xor8", 1) { b, f, t -> Checksums.xor8(b, f, t) and 0xFF },
        Algo("crc8 (poly 07)", 1) { b, f, t -> Checksums.crc8(b, f, t) and 0xFF },
        Algo("crc16-ccitt-false", 2) { b, f, t -> Checksums.crc16Ccitt(b, f, t, 0xFFFF) and 0xFFFF },
        Algo("crc16-xmodem", 2) { b, f, t -> Checksums.crc16Ccitt(b, f, t, 0x0000) and 0xFFFF },
        Algo("crc16-modbus", 2) { b, f, t -> Checksums.crc16Modbus(b, f, t) and 0xFFFF },
        Algo("sum16", 2) { b, f, t -> var s = 0; for (i in f until t) s += b[i].toInt() and 0xFF; s and 0xFFFF },
    )

    private fun detectChecksums(fs: List<ByteArray>, syncLen: Int): List<ChecksumGuess> {
        val distinct = fs.map { it.toList() }.distinct().size
        if (distinct < 2) return emptyList()
        val found = ArrayList<ChecksumGuess>()
        for (algo in ALGOS) for (from in listOf(0, syncLen).distinct()) for (le in if (algo.size == 1) listOf(true) else listOf(true, false)) {
            var ok = 0; var total = 0
            for (f in fs) {
                if (f.size < from + algo.size + 1) continue
                total++
                val end = f.size - algo.size
                val expect = algo.compute(f, from, end)
                var actual = 0
                for (k in 0 until algo.size) actual = actual or ((f[end + (if (le) k else algo.size - 1 - k)].toInt() and 0xFF) shl (8 * k))
                if (expect == actual) ok++
            }
            val ratio = if (total == 0) 0.0 else ok.toDouble() / total
            // One-byte algorithms hit by chance 1 time in 256: demand more evidence for them.
            if (total >= MIN_FRAMES && ratio >= 0.9 && (algo.size > 1 || total >= 5)) found += ChecksumGuess(algo.name, algo.size, le, from, ratio)
        }
        return found.sortedWith(compareByDescending<ChecksumGuess> { it.hitRatio }.thenByDescending { it.size })
    }
}
