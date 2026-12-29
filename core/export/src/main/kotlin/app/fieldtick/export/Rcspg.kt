package app.fieldtick.export

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.Reader
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.ZoneOffset

/**
 * One row of a RadiaCode spectrogram: the counts gathered in the [durationS] seconds that **end** at [endWallMs].
 * [counts] always has the file's channel count (short rows are padded with zeros on reading).
 */
class RcspgSample(val endWallMs: Long, val durationS: Int, val counts: LongArray)

/**
 * A RadiaCode spectrogram (`.rcspg`): the files the official apps export from their spectrogram library and that
 * `rcmultispg` / `rcspg_from_json` of radiacode-tools produce. The format has one energy calibration, in the stored
 * (lower-edge) convention `E = a0 + a1·x + a2·x²`, for the whole file.
 */
class RcspgFile(
    val name: String,
    val comment: String,
    val serial: String,
    /** Start of the recording (header `Timestamp`). */
    val startWallMs: Long,
    /** Header `Accumulation time`, s. */
    val accumulationTimeS: Long,
    val channels: Int,
    /** Header `Flags`; the writer sets [FLAG_CONTINUOUS] for a recording without gaps. */
    val flags: Int,
    /** The accumulated spectrum the detector held before the recording (second line): its time, calibration and counts. */
    val historicalDurationS: Long,
    val a0: Double,
    val a1: Double,
    val a2: Double,
    val historicalCounts: LongArray,
    val samples: List<RcspgSample>,
) {
    companion object {
        /** Bit 0 set = the recording was never interrupted (radiacode-tools: unset means "interrupted and resumed"). */
        const val FLAG_CONTINUOUS = 1
    }
}

/**
 * `.rcspg` reader and writer. Layout (facts shared by radiacode-tools' `rc_files.py`, MIT licence, and the official
 * apps' exports; credited in NOTICE), UTF-8, LF, tab-separated:
 * ```
 * Spectrogram: <name>\tTime: <yyyy-MM-dd HH:mm:ss>\tTimestamp: <FILETIME>\tAccumulation time: <s>\tChannels: <n>\tDevice serial: <serial>\tFlags: <n>\tComment: <text>
 * Spectrum: <hex bytes separated by spaces>         # little-endian: u32 time s, f32 a0, f32 a1, f32 a2, then u32 × channels
 * <FILETIME of the row's end>\t<duration s>\t<counts of channel 0>\t<channel 1>…   # one row per interval; trailing zero counts left out
 * ```
 * What is inferred rather than documented: the rows are the counts of the interval (not a running total) and their
 * timestamp is the interval's **end** (the first row of a real file lies one row duration after the header's start);
 * the header `Time` is only for people (this writer gives UTC, the app gives local time) and is ignored on reading.
 */
object RcspgFormat {
    const val MAX_BYTES: Long = 64L * 1024 * 1024
    const val MAX_ROWS: Int = 200_000
    const val MAX_CHANNELS: Int = 16_384
    private const val MAX_LINE_CHARS = 1 shl 20

    private const val HEADER_PREFIX = "Spectrogram:"
    private const val SPECTRUM_PREFIX = "Spectrum:"

    // ---- writing --------------------------------------------------------------------------------------------------

    fun write(file: RcspgFile, out: Writer) {
        require(file.channels in 1..MAX_CHANNELS) { "channels out of range" }
        val header = listOf(
            "Spectrogram: " + file.name.singleLineCell(),
            "Time: " + ExportFormat.pattern(Math.floorDiv(file.startWallMs, 1000L) * 1000L, "yyyy-MM-dd HH:mm:ss", ZoneOffset.UTC),
            "Timestamp: " + FileTime.fromEpochMs(file.startWallMs),
            "Accumulation time: " + file.accumulationTimeS,
            "Channels: " + file.channels,
            "Device serial: " + file.serial.singleLineCell(),
            "Flags: " + file.flags,
            "Comment: " + file.comment.singleLineCell(),
        )
        out.write(header.joinToString("\t"))
        out.write("\n")
        out.write(SPECTRUM_PREFIX + " " + historicalHex(file))
        out.write("\n")
        val sb = StringBuilder(file.channels * 2 + 40)
        for (s in file.samples) {
            sb.setLength(0)
            sb.append(FileTime.fromEpochMs(s.endWallMs)).append('\t').append(s.durationS)
            var last = s.counts.size
            while (last > 0 && s.counts[last - 1] == 0L) last--
            for (i in 0 until last) sb.append('\t').append(s.counts[i])
            sb.append('\n')
            out.write(sb.toString())
        }
        out.flush()
    }

    fun write(file: RcspgFile, out: OutputStream) = writeUtf8(out) { write(file, it) }

    fun toString(file: RcspgFile): String = java.io.StringWriter().also { write(file, it) }.toString()

    private fun historicalHex(file: RcspgFile): String {
        val n = file.channels
        val buf = ByteBuffer.allocate(16 + 4 * n).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(file.historicalDurationS.coerceIn(0, 0xFFFF_FFFFL).toInt())
        buf.putFloat(file.a0.toFloat()).putFloat(file.a1.toFloat()).putFloat(file.a2.toFloat())
        for (i in 0 until n) buf.putInt(file.historicalCounts.getOrElse(i) { 0L }.coerceIn(0, 0xFFFF_FFFFL).toInt())
        val hex = "0123456789ABCDEF"
        val sb = StringBuilder(buf.capacity() * 3)
        for (b in buf.array()) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(hex[(b.toInt() shr 4) and 0xF]).append(hex[b.toInt() and 0xF])
        }
        return sb.toString()
    }

    // ---- reading --------------------------------------------------------------------------------------------------

    /** @throws ExportFormatException on anything that is not a well-formed spectrogram or exceeds the limits. */
    fun read(input: InputStream): RcspgFile {
        val limited = object : java.io.FilterInputStream(input) {
            var total = 0L
            override fun read(): Int = super.read().also { if (it >= 0) count(1) }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it.toLong()) }
            private fun count(n: Long) {
                total += n
                if (total > MAX_BYTES) throw ExportFormatException("Spectrogram file is larger than ${MAX_BYTES / (1024 * 1024)} MiB")
            }
        }
        return read(InputStreamReader(limited, Charsets.UTF_8))
    }

    fun read(reader: Reader): RcspgFile {
        val br = if (reader is BufferedReader) reader else reader.buffered()
        var lineNo = 0
        fun next(): String? {
            val sb = StringBuilder()
            while (true) {
                val c = br.read()
                if (c < 0) return if (sb.isEmpty()) null else sb.toString().also { lineNo++ }
                if (c == '\n'.code) { lineNo++; return sb.toString().trimEnd('\r') }
                if (sb.length >= MAX_LINE_CHARS) throw ExportFormatException("Spectrogram line ${lineNo + 1} is too long")
                sb.append(c.toChar())
            }
        }

        val first = next()?.removePrefix("\uFEFF") ?: throw ExportFormatException("Empty spectrogram file")
        if (!first.startsWith(HEADER_PREFIX)) throw ExportFormatException("Not a RadiaCode spectrogram (no \"Spectrogram:\" header)")
        val fields = LinkedHashMap<String, String>()
        for (cell in first.split('\t')) {
            val i = cell.indexOf(':')
            if (i <= 0) continue
            fields.putIfAbsent(cell.substring(0, i).trim().lowercase(), cell.substring(i + 1).trim())
        }
        val spectrumLine = next() ?: throw ExportFormatException("Spectrogram has no \"Spectrum:\" line")
        if (!spectrumLine.startsWith(SPECTRUM_PREFIX)) throw ExportFormatException("Second line is not \"Spectrum:\"")
        val hist = parseHistorical(spectrumLine.substring(SPECTRUM_PREFIX.length))
        val channels = (fields["channels"]?.toIntOrNull() ?: hist.counts.size).also {
            if (it !in 1..MAX_CHANNELS) throw ExportFormatException("Unsupported channel count $it")
        }
        val startMs = fields["timestamp"]?.toLongOrNull()?.takeIf { it > 0 }?.let(FileTime::toEpochMs) ?: 0L

        val rows = ArrayList<RcspgSample>()
        while (true) {
            val line = next() ?: break
            if (line.isBlank()) continue
            if (rows.size >= MAX_ROWS) throw ExportFormatException("More than $MAX_ROWS spectrogram rows")
            rows += parseRow(line, channels, lineNo)
        }
        return RcspgFile(
            name = fields["spectrogram"].orEmpty(), comment = fields["comment"].orEmpty(), serial = fields["device serial"].orEmpty(),
            startWallMs = startMs, accumulationTimeS = fields["accumulation time"]?.toLongOrNull() ?: rows.sumOf { it.durationS.toLong() },
            channels = channels, flags = fields["flags"]?.toIntOrNull() ?: 0,
            historicalDurationS = hist.durationS, a0 = hist.a0, a1 = hist.a1, a2 = hist.a2,
            historicalCounts = hist.counts.copyOf(channels), samples = rows,
        )
    }

    fun read(text: String): RcspgFile = read(java.io.StringReader(text))

    private class Historical(val durationS: Long, val a0: Double, val a1: Double, val a2: Double, val counts: LongArray)

    private fun parseHistorical(hexText: String): Historical {
        val tokens = hexText.trim().split(' ', '\t').filter { it.isNotEmpty() }
        if (tokens.size < 16 || (tokens.size - 16) % 4 != 0) throw ExportFormatException("The \"Spectrum:\" line has an unexpected length")
        if ((tokens.size - 16) / 4 > MAX_CHANNELS) throw ExportFormatException("The \"Spectrum:\" line has too many channels")
        val bytes = ByteArray(tokens.size)
        for ((i, t) in tokens.withIndex()) {
            bytes[i] = (t.toIntOrNull(16)?.takeIf { t.length <= 2 && it in 0..255 } ?: throw ExportFormatException("Bad hex byte \"${t.take(8)}\"")).toByte()
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val duration = buf.int.toLong() and 0xFFFF_FFFFL
        val a0 = buf.float.toDouble(); val a1 = buf.float.toDouble(); val a2 = buf.float.toDouble()
        if (!a0.isFinite() || !a1.isFinite() || !a2.isFinite()) throw ExportFormatException("Non-finite calibration")
        val counts = LongArray((tokens.size - 16) / 4) { buf.int.toLong() and 0xFFFF_FFFFL }
        return Historical(duration, a0, a1, a2, counts)
    }

    private fun parseRow(line: String, channels: Int, lineNo: Int): RcspgSample {
        val parts = line.trim().split('\t', ' ').filter { it.isNotEmpty() }
        if (parts.size < 2) throw ExportFormatException("Spectrogram row $lineNo has no duration")
        if (parts.size - 2 > channels) throw ExportFormatException("Spectrogram row $lineNo has more than $channels counts")
        val ft = parts[0].toLongOrNull() ?: throw ExportFormatException("Spectrogram row $lineNo: bad timestamp")
        if (ft <= 0) throw ExportFormatException("Spectrogram row $lineNo: bad timestamp")
        val duration = parts[1].toIntOrNull()?.takeIf { it >= 0 } ?: throw ExportFormatException("Spectrogram row $lineNo: bad duration")
        val counts = LongArray(channels)
        for (i in 2 until parts.size) {
            counts[i - 2] = parts[i].toLongOrNull()?.takeIf { it >= 0 } ?: throw ExportFormatException("Spectrogram row $lineNo: bad count")
        }
        return RcspgSample(FileTime.toEpochMs(ft), duration, counts)
    }
}
