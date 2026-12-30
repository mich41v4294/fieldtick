package app.fieldtick.detector.bgeigie

import app.fieldtick.codec.Checksums
import app.fieldtick.detector.DevicePosition
import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.framing.StreamFramer
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * Safecast bGeigie (Nano with BLEbee, bGeigieCast, bGeigieZen) BLE protocol. Pure functions.
 *
 * The device streams its log sentence over a BLE serial bridge, split into notifications of at most
 * 20 bytes, every 5 s:
 *
 * `$BNRDD,devId,ISO8601,cpm,cp5s,total,A|V,lat ddmm.mmmm,N|S,lon dddmm.mmmm,E|W,alt,A|V,nsat,hdop*CK`
 *
 * `CK` is the NMEA checksum: XOR of every character between `$` and `*`, two hex digits. Whether a
 * CR/LF follows is not documented for the BLE path, so sentences are framed from `$` to `*CK`
 * ([SentenceFramer]) and line ends are ignored. Format facts: Safecast bGeigieNanoKit README.
 */
object BGeigieProtocol {
    /** BLEbee-compatible serial service (Safecast bGeigieCast `bluetooth_settings.h`). */
    val SERVICE: UUID = UUID.fromString("ef080d8c-c3be-41ff-bd3f-05a5f4795d7f")
    /**
     * Named `CHARACTERISTIC_DATA_RX_UUID` in the firmware (RX from the module's serial side), but it
     * is READ|NOTIFY and the firmware calls `notify()` on it: the phone subscribes here.
     */
    val DATA_NOTIFY: UUID = UUID.fromString("a1e8f5b1-696b-4e4c-87c6-69dfe0b0093b")
    /** `CHARACTERISTIC_DATA_TX_UUID`: READ|WRITE|WRITE_NR. FieldTick never writes it. */
    val DATA_WRITE: UUID = UUID.fromString("1494440e-9a58-4cc0-81e4-ddea7f74f623")

    const val NOMINAL_INTERVAL_MS = 5_000L
    const val CP5S_WINDOW_MS = 5_000L
    const val MAX_SENTENCE = 160
    const val BLE_SEGMENT = 20

    /** Safecast's conversion for the LND 7317 pancake tube (Cs-137): 334 CPM per µSv/h. */
    const val CPM_PER_MICRO_SV_H = 334.0
    const val CPS_PER_MICRO_SV_H = CPM_PER_MICRO_SV_H / 60.0

    private val HEADER = Regex("^B[A-Z]*RDD$")

    data class Sentence(
        val header: String,
        val deviceId: String,
        val deviceTimeWallMs: Long?,
        val cpm: Long,
        val cp5s: Long,
        val total: Long,
        /** 'A': counter has run more than a minute and the CPM is not zero; 'V' otherwise. */
        val radiationValid: Boolean,
        /** Null when the GPS fix is void or the coordinates are missing/invalid. */
        val position: DevicePosition?,
        val gpsValid: Boolean,
    ) {
        val model: String get() = modelName(header)
    }

    sealed interface Parsed {
        data class Ok(val sentence: Sentence) : Parsed
        data class Bad(val reason: String) : Parsed
    }

    fun modelName(header: String): String = when (header) {
        "BNRDD" -> "bGeigie Nano"
        "BMRDD" -> "bGeigie Mini"
        "BNXRDD" -> "bGeigie NX"
        else -> "bGeigie"
    }

    /** NMEA XOR over [body] (the characters between `$` and `*`). */
    fun checksum(body: String): Int = Checksums.nmeaXor(body)

    /** Appends `*CK` to `$body`. */
    fun withChecksum(body: String): String = "$" + body + "*" + "%02X".format(checksum(body))

    fun parse(text: String): Parsed {
        val s = text.trim()
        if (!s.startsWith("$")) return Parsed.Bad("no leading \$")
        val star = s.lastIndexOf('*')
        if (star < 0 || star + 3 != s.length) return Parsed.Bad("no *checksum")
        val body = s.substring(1, star)
        val ck = s.substring(star + 1).toIntOrNull(16) ?: return Parsed.Bad("checksum not hex")
        if (checksum(body) != ck) return Parsed.Bad("checksum mismatch")
        val f = body.split(',')
        if (f.size < 15) return Parsed.Bad("${f.size} fields, expected 15")
        if (!HEADER.matches(f[0])) return Parsed.Bad("unknown header ${f[0]}")
        val devId = f[1].trim().takeIf { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c == '-' } } ?: return Parsed.Bad("bad device id")
        val cpm = f[3].toLongOrNull()?.takeIf { it >= 0 } ?: return Parsed.Bad("bad cpm")
        val cp5s = f[4].toLongOrNull()?.takeIf { it >= 0 } ?: return Parsed.Bad("bad cp5s")
        val total = f[5].toLongOrNull()?.takeIf { it >= 0 } ?: return Parsed.Bad("bad total")
        val radValid = when (f[6]) { "A" -> true; "V" -> false; else -> return Parsed.Bad("bad validity flag") }
        val time = runCatching { Instant.parse(f[2]).toEpochMilli() }.getOrNull()
        val gpsValid = f[12] == "A"
        val position = if (!gpsValid) null else runCatching {
            val lat = coordinate(f[7], 2) * hemisphere(f[8], 'N', 'S')
            val lon = coordinate(f[9], 3) * hemisphere(f[10], 'E', 'W')
            DevicePosition(
                latitude = lat, longitude = lon,
                altitudeM = f[11].toDoubleOrNull()?.takeIf { it.isFinite() },
                hdop = f[14].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 },
                satellites = f[13].toIntOrNull()?.takeIf { it >= 0 },
                deviceTimeWallMs = time,
            )
        }.getOrNull()
        return Parsed.Ok(Sentence(f[0], devId, time, cpm, cp5s, total, radValid, position, gpsValid))
    }

    /** `ddmm.mmmm` / `dddmm.mmmm` → decimal degrees. */
    fun coordinate(v: String, degreeDigits: Int): Double {
        require(v.length > degreeDigits + 1) { "short coordinate" }
        val deg = v.substring(0, degreeDigits).toInt()
        val min = v.substring(degreeDigits).toDouble()
        require(min in 0.0..<60.0) { "minutes $min" }
        return deg + min / 60.0
    }

    private fun hemisphere(v: String, pos: Char, neg: Char): Double = when (v.singleOrNull()) {
        pos -> 1.0
        neg -> -1.0
        else -> throw IllegalArgumentException("hemisphere $v")
    }

    /** `ddmm.mmmm` text for the simulator. */
    fun formatCoordinate(decimal: Double, degreeDigits: Int): String {
        val a = kotlin.math.abs(decimal)
        val deg = a.toInt()
        val min = (a - deg) * 60.0
        return "%0${degreeDigits}d%07.4f".format(Locale.ROOT, deg, min)
    }

    fun newFramer(): StreamFramer = SentenceFramer()

    /**
     * Frames `$…*CK` sentences from a byte stream regardless of line ends. Bytes outside a sentence
     * (CR, LF, `#` comment lines, noise) are dropped; whitespace silently, anything else reported.
     * A new `$` before the `*CK` of the current sentence abandons it (a lost notification).
     */
    class SentenceFramer(private val maxLength: Int = MAX_SENTENCE) : StreamFramer {
        private val buf = ByteArrayOutputStream()
        private val junk = ByteArrayOutputStream()
        private var inSentence = false
        private var afterStar = -1 // hex digits seen after '*', or -1

        override fun reset() { buf.reset(); junk.reset(); inSentence = false; afterStar = -1 }

        override fun feed(bytes: ByteArray): List<FramerOutput> {
            val out = ArrayList<FramerOutput>()
            for (b in bytes) {
                val c = b.toInt() and 0xFF
                if (c == '$'.code) {
                    if (inSentence && buf.size() > 0) out += FramerOutput.Discarded(buf.toByteArray(), "sentence cut short")
                    flushJunk(out)
                    buf.reset(); buf.write(c); inSentence = true; afterStar = -1
                    continue
                }
                if (!inSentence) {
                    if (c != '\r'.code && c != '\n'.code && c != ' '.code && c != 0) junk.write(c)
                    if (c == '\n'.code) flushJunk(out)
                    continue
                }
                buf.write(c)
                when {
                    afterStar >= 0 -> {
                        afterStar++
                        if (afterStar == 2) {
                            out += FramerOutput.Frame(buf.toByteArray())
                            buf.reset(); inSentence = false; afterStar = -1
                        }
                    }
                    c == '*'.code -> afterStar = 0
                    c == '\r'.code || c == '\n'.code -> {
                        out += FramerOutput.Discarded(buf.toByteArray(), "line end before checksum")
                        buf.reset(); inSentence = false
                    }
                }
                if (inSentence && buf.size() > maxLength) {
                    out += FramerOutput.Discarded(buf.toByteArray(), "sentence longer than $maxLength")
                    buf.reset(); inSentence = false; afterStar = -1
                }
            }
            if (junk.size() > maxLength) flushJunk(out)
            return out
        }

        private fun flushJunk(out: MutableList<FramerOutput>) {
            if (junk.size() > 0) { out += FramerOutput.Discarded(junk.toByteArray(), "bytes outside a sentence"); junk.reset() }
        }
    }
}
