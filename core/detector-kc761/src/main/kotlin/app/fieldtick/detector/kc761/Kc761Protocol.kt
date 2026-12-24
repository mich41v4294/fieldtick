package app.fieldtick.detector.kc761

import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.framing.StreamFramer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs

/**
 * KC761A/B/C/CN (MEASALL / DEEPACE) wire protocol, read side only. Pure functions.
 *
 * Facts from GImDX/kc761-ha (MIT), which transcribes the vendor's programming manual V1.8 and records
 * field-level evidence from one device (docs/drivers/KC761.md):
 *
 * - Requests have no length field: `[00, cmd, sync, 00]`, spectrum `[00, 52, sync, source, 00]`.
 *   Read commands: 0x52 spectrum, 0x53 status, 0x54 device info, 0x55 calibration.
 *   Writes 0x62/0x63/0x66 exist; **0x64 writes calibration and must never be sent**. This driver
 *   encodes no write at all.
 * - Every device frame: `SYNC u8 (echo of the request's, or the device's for pushes) | FLAG u8 |
 *   BAG_LEN u16 LE (whole frame incl. this header) | payload`. No checksum.
 * - Flags: A0 spectrum reply, A1 spectrum push, A2 status reply, A3 status push, A4 pulse stream,
 *   A5 device info, A6 calibration, AA command ack. Fixed lengths: A2/A3 81, A5 100, A6 150, AA 6.
 * - Little-endian integers and floats; "FP16" is IEEE-754 binary16 (confirmed on one device).
 */
object Kc761Protocol {
    /** Service carrying the NUS RX/TX characteristics on the one device examined. */
    val SERVICE: UUID = UUID.fromString("59462f12-9543-9999-12c8-58b459a2712d")
    /** The device stays silent when the ATT MTU is below this (manual). */
    const val MIN_MTU = 185
    const val PREFERRED_MTU = 517
    /** Observed wired RJ45/PoE TCP server port (undocumented in manual; kc761-ha / survey §2.1). */
    const val DEFAULT_TCP_PORT = 7601

    const val CMD_GET_MC_DATA = 0x52
    const val CMD_GET_STA = 0x53
    const val CMD_GET_DEVICE_INFO = 0x54
    const val CMD_GET_CAL_DATA = 0x55
    /** The only commands this driver can encode. */
    val READ_COMMANDS = setOf(CMD_GET_MC_DATA, CMD_GET_STA, CMD_GET_DEVICE_INFO, CMD_GET_CAL_DATA)

    const val FLAG_MC_QUERY = 0xA0
    const val FLAG_MC_UPLOAD = 0xA1
    const val FLAG_STATUS_QUERY = 0xA2
    const val FLAG_STATUS_UPLOAD = 0xA3
    const val FLAG_STREAM = 0xA4
    const val FLAG_DEVICE_INFO = 0xA5
    const val FLAG_CAL = 0xA6
    const val FLAG_ACK = 0xAA

    const val HEADER = 4
    val FIXED_LENGTHS = mapOf(FLAG_STATUS_QUERY to 81, FLAG_STATUS_UPLOAD to 81, FLAG_DEVICE_INFO to 100, FLAG_CAL to 150, FLAG_ACK to 6)
    /** Largest documented spectrum fragment: 512 channels. */
    const val MAX_MC_CHANNELS = 512
    const val MAX_MC_FRAME = 9 + 2 * MAX_MC_CHANNELS
    const val MAX_STREAM_FRAME = HEADER + 2 * MAX_MC_CHANNELS

    val SPECTRUM_SIZES = listOf(1024, 2048, 4096)
    const val SOURCE_GAMMA = 0

    val MODEL_NAMES = mapOf(10 to "KC761", 11 to "KC761", 12 to "KC761A/B", 13 to "KC761C", 14 to "KC761CN")
    val SENSOR_NAMES = mapOf(
        0x00 to "none", 0x01 to "KC7601.21 CsI", 0x02 to "KC7601.24 CsI", 0x03 to "KC7601.25 CsI", 0x04 to "KC7601.26 CsI",
        0x05 to "PIN", 0x06 to "PIN", 0x07 to "PIN", 0x08 to "KC7601.31 6Li",
    )

    class Frame(val sync: Int, val flag: Int, val payload: ByteArray) {
        override fun toString() = "Frame(sync=$sync, flag=0x%02x, ${payload.size} B)".format(flag)
    }

    // ---- requests ------------------------------------------------------------------------------

    fun encodeRead(command: Int, sync: Int, source: Int? = null): ByteArray {
        require(command in READ_COMMANDS) { "0x%02x is not a read command".format(command) }
        return if (command == CMD_GET_MC_DATA) {
            require(source != null && source in 0..2) { "spectrum source 0..2" }
            byteArrayOf(0, command.toByte(), sync.toByte(), source.toByte(), 0)
        } else {
            require(source == null) { "source only for spectrum reads" }
            byteArrayOf(0, command.toByte(), sync.toByte(), 0)
        }
    }

    /** Frames a payload (simulator and tests). */
    fun frame(sync: Int, flag: Int, payload: ByteArray): ByteArray {
        val len = HEADER + payload.size
        return byteArrayOf(sync.toByte(), flag.toByte(), len.toByte(), (len ushr 8).toByte()) + payload
    }

    /** A plausible total length for [flag], or false. Bounds every variable frame. */
    fun plausibleLength(flag: Int, len: Int): Boolean {
        FIXED_LENGTHS[flag]?.let { return len == it }
        return when (flag) {
            FLAG_MC_QUERY, FLAG_MC_UPLOAD -> len in 9..MAX_MC_FRAME && (len - 9) % 2 == 0
            FLAG_STREAM -> len in HEADER..MAX_STREAM_FRAME && (len - HEADER) % 2 == 0
            else -> false
        }
    }

    fun newFramer(): StreamFramer = Kc761Framer()

    /**
     * There is no sync word or checksum, so the framer looks for a known FLAG at offset 1 whose
     * BAG_LEN is plausible for it, and resynchronises one byte at a time otherwise. Variable frames are
     * capped at the largest documented size, so a garbage header can't swallow seconds of data.
     */
    class Kc761Framer : StreamFramer {
        private var buf = ByteArray(0)
        override fun reset() { buf = ByteArray(0) }

        override fun feed(bytes: ByteArray): List<FramerOutput> {
            buf += bytes
            val out = ArrayList<FramerOutput>()
            var junk = 0
            while (buf.size - junk >= HEADER) {
                val flag = buf[junk + 1].toInt() and 0xFF
                val len = (buf[junk + 2].toInt() and 0xFF) or ((buf[junk + 3].toInt() and 0xFF) shl 8)
                if (!plausibleLength(flag, len)) { junk++; continue }
                if (junk > 0) { out += FramerOutput.Discarded(buf.copyOf(junk), "no frame header"); buf = buf.copyOfRange(junk, buf.size); junk = 0 }
                if (buf.size < len) return out
                out += FramerOutput.Frame(buf.copyOf(len))
                buf = buf.copyOfRange(len, buf.size)
            }
            if (junk > 0) { out += FramerOutput.Discarded(buf.copyOf(junk), "no frame header"); buf = buf.copyOfRange(junk, buf.size) }
            return out
        }
    }

    fun decode(frame: ByteArray): Frame? {
        if (frame.size < HEADER) return null
        val len = (frame[2].toInt() and 0xFF) or ((frame[3].toInt() and 0xFF) shl 8)
        if (len != frame.size) return null
        return Frame(frame[0].toInt() and 0xFF, frame[1].toInt() and 0xFF, frame.copyOfRange(HEADER, frame.size))
    }

    // ---- binary16 ------------------------------------------------------------------------------

    /** IEEE-754 binary16 → Double (JVM 17 has no Float.float16ToFloat). */
    fun halfToDouble(bits: Int): Double {
        val sign = if (bits and 0x8000 != 0) -1.0 else 1.0
        val exp = (bits ushr 10) and 0x1F
        val mant = bits and 0x3FF
        return when (exp) {
            0 -> sign * mant * Math.pow(2.0, -24.0)
            0x1F -> if (mant == 0) sign * Double.POSITIVE_INFINITY else Double.NaN
            else -> sign * (1.0 + mant / 1024.0) * Math.pow(2.0, (exp - 15).toDouble())
        }
    }

    /** Double → IEEE-754 binary16, round to nearest (simulator). */
    fun doubleToHalf(v: Double): Int {
        if (v.isNaN()) return 0x7E00
        val sign = if (v < 0 || (v == 0.0 && 1.0 / v < 0)) 0x8000 else 0
        val a = abs(v)
        if (a >= 65520.0) return sign or 0x7C00
        if (a < Math.pow(2.0, -14.0)) return sign or Math.round(a / Math.pow(2.0, -24.0)).toInt()
        var exp = Math.getExponent(a)
        var mant = Math.round((a / Math.pow(2.0, exp.toDouble()) - 1.0) * 1024.0).toInt()
        if (mant == 1024) { mant = 0; exp++ }
        return sign or ((exp + 15) shl 10) or mant
    }

    // ---- status (A2/A3) -------------------------------------------------------------------------

    data class ChannelReading(
        /** Counts in the last second; null when the channel is off (−1). */
        val rawCps: Int?,
        /** mGy/h, null when off. */
        val rawDoseRateMilliGyH: Double?,
        /** mSv/h, null when off. Confirmed on one device: ×1000 = the vendor UI's µSv/h. */
        val rawDoseEqRateMilliSvH: Double?,
        val avgCps: Double?,
        val avgDoseEqRateMilliSvH: Double?,
    ) {
        val doseEqRateMicroSvH: Double? get() = rawDoseEqRateMilliSvH?.times(1000.0)
    }

    data class Status(
        val sensorStatus: Int,
        val volumeStatus: Int,
        val ledScreenStatus: Int,
        val autoUpload: Boolean,
        /** Low 7 bits of BAT_PERCENT; null when > 100. */
        val batteryPct: Int?,
        /** Bit 7 of BAT_PERCENT: meaning unknown. */
        val batteryFlagBit7: Boolean,
        val pressureHpa: Int,
        val temperatureC: Double,
        val deviceTimeEpochS: Long,
        /** RAD0 gamma, RAD1 neutron, RAD2 PIN. */
        val channels: List<ChannelReading>,
        val pushed: Boolean,
    ) {
        /** 0 gamma, 1 neutron, 2 PIN. */
        val activeSensor: Int get() = sensorStatus and 0x03
        val gamma: ChannelReading get() = channels[0]
    }

    private fun le(p: ByteArray): ByteBuffer = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)

    /** Decodes an A2/A3 status payload (77 bytes). Null when implausible (garbage, misframed). */
    fun parseStatus(f: Frame): Status? {
        if (f.flag != FLAG_STATUS_QUERY && f.flag != FLAG_STATUS_UPLOAD) return null
        val p = f.payload
        if (p.size != 77) return null
        val b = le(p)
        val auto = p[3].toInt() and 0xFF
        if (auto > 1) return null
        if ((p[0].toInt() and 0x03) == 3) return null
        val batRaw = p[4].toInt() and 0xFF
        val temp = b.getShort(7) / 10.0
        if (temp !in -60.0..120.0) return null
        val channels = (0 until 3).map { k ->
            val o = 29 + 16 * k
            val cps = b.getInt(o)
            if (cps < -1 || cps > 10_000_000) return null
            fun h(at: Int): Double? {
                val v = halfToDouble(b.getShort(at).toInt() and 0xFFFF)
                if (!v.isFinite()) return Double.NaN
                return if (v == -1.0) null else v
            }
            val dose = h(o + 4); val eq = h(o + 6); val avgEq = h(o + 14)
            val avgCps = b.getFloat(o + 8).toDouble()
            if (listOf(dose, eq, avgEq).any { it != null && (it.isNaN() || it < 0) }) return null
            if (!avgCps.isFinite() || (avgCps < 0 && avgCps != -1.0)) return null
            ChannelReading(cps.takeIf { it >= 0 }, dose, eq, avgCps.takeIf { it >= 0 }, avgEq)
        }
        return Status(
            sensorStatus = p[0].toInt() and 0xFF,
            volumeStatus = p[1].toInt() and 0xFF,
            ledScreenStatus = p[2].toInt() and 0xFF,
            autoUpload = auto == 1,
            batteryPct = (batRaw and 0x7F).takeIf { it <= 100 },
            batteryFlagBit7 = batRaw and 0x80 != 0,
            pressureHpa = b.getShort(5).toInt() and 0xFFFF,
            temperatureC = temp,
            deviceTimeEpochS = b.getInt(9).toLong() and 0xFFFFFFFFL,
            channels = channels,
            pushed = f.flag == FLAG_STATUS_UPLOAD,
        )
    }

    /** Status payload (simulator and tests). [battery] is the raw byte. */
    fun encodeStatus(
        sensorStatus: Int = 0x04, volumeStatus: Int = 0x0D, ledScreenStatus: Int = 0x07, autoUpload: Boolean = true,
        battery: Int = 87, pressureHpa: Int = 993, temperatureTenths: Int = 309, deviceTimeEpochS: Long = 1_798_027_200L,
        gamma: Triple<Int, Double, Double>, // raw cps, dose mGy/h, dose eq mSv/h
    ): ByteArray {
        val p = ByteArray(77)
        val b = le(p)
        p[0] = sensorStatus.toByte(); p[1] = volumeStatus.toByte(); p[2] = ledScreenStatus.toByte(); p[3] = (if (autoUpload) 1 else 0).toByte()
        p[4] = battery.toByte()
        b.putShort(5, pressureHpa.toShort()); b.putShort(7, temperatureTenths.toShort()); b.putInt(9, deviceTimeEpochS.toInt())
        for (k in 0 until 3) {
            val o = 29 + 16 * k
            val off = k != 0
            b.putInt(o, if (off) -1 else gamma.first)
            b.putShort(o + 4, doubleToHalf(if (off) -1.0 else gamma.second).toShort())
            b.putShort(o + 6, doubleToHalf(if (off) -1.0 else gamma.third).toShort())
            b.putFloat(o + 8, if (off) -1f else 0f) // the examined device reports 0 for AVG
            b.putShort(o + 12, doubleToHalf(if (off) -1.0 else 0.0).toShort())
            b.putShort(o + 14, doubleToHalf(if (off) -1.0 else 0.0).toShort())
        }
        return p
    }

    // ---- device info (A5) ----------------------------------------------------------------------

    data class DeviceInfo(
        val model: Int,
        val hardwareVersion: Int,
        val firmwareVersion: Int,
        val coprocessorVersion: Int,
        val sensorTypes: List<Int>,
        val deviceId: String,
        /** Per channel: spectrum runtime s, dose runtime s, cumulative dose, cumulative dose eq (units disputed). */
        val cumulative: List<Cumulative>,
    ) {
        val modelName: String get() = MODEL_NAMES[model] ?: "KC761 (model $model)"
        /** "1.2" for 12. */
        val hardwareText: String get() = "${hardwareVersion / 10}.${hardwareVersion % 10}"
        /** "1.80" for 180: integer split, keeps the trailing zero. */
        val firmwareText: String get() = formatFirmware(firmwareVersion)
        val coprocessorText: String get() = formatCoprocessor(coprocessorVersion)
    }

    data class Cumulative(val spectrumRuntimeS: Long, val doseRuntimeS: Long, val dose: Double, val doseEq: Double)

    fun formatFirmware(v: Int): String = "${v / 100}.%02d".format(v % 100)

    /** The examined device reports 11 for what the vendor UI shows as v1.1; the manual says /100. */
    fun formatCoprocessor(v: Int): String = if (v in 10..99) "${v / 10}.${v % 10}" else formatFirmware(v)

    fun parseDeviceInfo(f: Frame): DeviceInfo? {
        if (f.flag != FLAG_DEVICE_INFO || f.payload.size != 96) return null
        val p = f.payload
        val b = le(p)
        var idBytes = p.copyOfRange(32, 48)
        var end = idBytes.size
        while (end > 0 && (idBytes[end - 1].toInt() == 0 || idBytes[end - 1].toInt() == 0x20)) end--
        idBytes = idBytes.copyOf(end)
        if (idBytes.isEmpty() || idBytes.any { it < 0x20 || it > 0x7E }) return null
        val cumulative = (0 until 3).map { k ->
            val o = 48 + 16 * k
            Cumulative(b.getInt(o).toLong() and 0xFFFFFFFFL, b.getInt(o + 4).toLong() and 0xFFFFFFFFL, b.getFloat(o + 8).toDouble(), b.getFloat(o + 12).toDouble())
        }
        return DeviceInfo(
            model = p[0].toInt() and 0xFF, hardwareVersion = p[1].toInt() and 0xFF, firmwareVersion = p[2].toInt() and 0xFF,
            coprocessorVersion = p[3].toInt() and 0xFF, sensorTypes = (4..6).map { p[it].toInt() and 0xFF },
            deviceId = String(idBytes, Charsets.US_ASCII), cumulative = cumulative,
        )
    }

    fun encodeDeviceInfo(i: DeviceInfo): ByteArray {
        val p = ByteArray(96)
        val b = le(p)
        p[0] = i.model.toByte(); p[1] = i.hardwareVersion.toByte(); p[2] = i.firmwareVersion.toByte(); p[3] = i.coprocessorVersion.toByte()
        i.sensorTypes.forEachIndexed { k, v -> p[4 + k] = v.toByte() }
        i.deviceId.toByteArray(Charsets.US_ASCII).copyInto(p, 32)
        i.cumulative.forEachIndexed { k, c ->
            val o = 48 + 16 * k
            b.putInt(o, c.spectrumRuntimeS.toInt()); b.putInt(o + 4, c.doseRuntimeS.toInt()); b.putFloat(o + 8, c.dose.toFloat()); b.putFloat(o + 12, c.doseEq.toFloat())
        }
        return p
    }

    // ---- calibration (A6) ----------------------------------------------------------------------

    /** Cubic `a·x³ + b·x² + c·x + d` in keV. */
    data class Cubic(val a: Double, val b: Double, val c: Double, val d: Double) {
        fun at(x: Double) = ((a * x + b) * x + c) * x + d
    }

    data class Calibration(
        val factoryVersion: Int,
        /** 1 = the user's custom curve is active. */
        val customSelected: Boolean,
        val zoom: List<Double>,
        val offset: List<Double>,
        val custom: Cubic,
        val channel1: Cubic,
        val channel2: Cubic,
        val gammaLow: Cubic,
        val gammaMiddle: Cubic,
        val gammaHigh: Cubic,
        val node1: Int,
        val node2: Int,
    ) {
        /** Energy (keV) of [channel] on [source], exactly as the vendor software computes it. */
        fun energyKeV(source: Int, channel: Double): Double {
            val curve = when (source) {
                0 -> when {
                    customSelected -> custom
                    factoryVersion == 2 -> if (channel < node1) gammaLow else if (channel <= node2) gammaMiddle else gammaHigh
                    else -> gammaMiddle
                }
                1 -> channel1
                else -> channel2
            }
            return curve.at(channel) * zoom[source] + offset[source]
        }

        /** True when the gamma calibration is three segments (refit needed for one polynomial). */
        val gammaPiecewise: Boolean get() = !customSelected && factoryVersion == 2
    }

    fun parseCalibration(f: Frame): Calibration? {
        if (f.flag != FLAG_CAL || f.payload.size != 146) return null
        val b = le(f.payload)
        val select = f.payload[1].toInt() and 0xFF
        if (select > 1) return null
        fun fl(at: Int) = b.getFloat(at).toDouble()
        fun cubic(at: Int) = Cubic(fl(at), fl(at + 4), fl(at + 8), fl(at + 12))
        val c = Calibration(
            factoryVersion = f.payload[0].toInt() and 0xFF, customSelected = select == 1,
            zoom = listOf(fl(2), fl(10), fl(18)), offset = listOf(fl(6), fl(14), fl(22)),
            custom = cubic(46), channel1 = cubic(62), channel2 = cubic(78),
            gammaLow = cubic(94), gammaMiddle = cubic(110), gammaHigh = cubic(126),
            node1 = b.getShort(142).toInt() and 0xFFFF, node2 = b.getShort(144).toInt() and 0xFFFF,
        )
        val all = c.zoom + c.offset + listOf(c.custom, c.channel1, c.channel2, c.gammaLow, c.gammaMiddle, c.gammaHigh).flatMap { listOf(it.a, it.b, it.c, it.d) }
        return c.takeIf { all.all { it.isFinite() } }
    }

    fun encodeCalibration(c: Calibration): ByteArray {
        val p = ByteArray(146)
        val b = le(p)
        p[0] = c.factoryVersion.toByte(); p[1] = (if (c.customSelected) 1 else 0).toByte()
        for (k in 0 until 3) { b.putFloat(2 + 8 * k, c.zoom[k].toFloat()); b.putFloat(6 + 8 * k, c.offset[k].toFloat()) }
        fun put(at: Int, q: Cubic) { b.putFloat(at, q.a.toFloat()); b.putFloat(at + 4, q.b.toFloat()); b.putFloat(at + 8, q.c.toFloat()); b.putFloat(at + 12, q.d.toFloat()) }
        put(46, c.custom); put(62, c.channel1); put(78, c.channel2); put(94, c.gammaLow); put(110, c.gammaMiddle); put(126, c.gammaHigh)
        b.putShort(142, c.node1.toShort()); b.putShort(144, c.node2.toShort())
        return p
    }

    /**
     * Polynomial `E(ch) = Σ cᵢ·chⁱ` (keV) for FieldTick's [app.fieldtick.detector.DetectorSpectrum]:
     * a single cubic is mapped exactly to `[d·z+o, c·z, b·z, a·z]`; a three-segment factory curve is
     * refitted by least squares over [channels] and the worst deviation is returned with it.
     */
    fun gammaPolynomial(cal: Calibration, channels: Int): Pair<List<Double>, Double> {
        val z = cal.zoom[0]
        val o = cal.offset[0]
        if (!cal.gammaPiecewise) {
            val q = if (cal.customSelected) cal.custom else cal.gammaMiddle
            return listOf(q.d * z + o, q.c * z, q.b * z, q.a * z) to 0.0
        }
        // Least squares on a scaled axis (x = ch / n) for conditioning, then rescale.
        val n = channels.toDouble()
        val ata = Array(4) { DoubleArray(4) }
        val atb = DoubleArray(4)
        for (ch in 0 until channels) {
            val x = ch / n
            val y = cal.energyKeV(0, ch.toDouble())
            val pw = doubleArrayOf(1.0, x, x * x, x * x * x)
            for (i in 0 until 4) { atb[i] += pw[i] * y; for (j in 0 until 4) ata[i][j] += pw[i] * pw[j] }
        }
        val s = solve4(ata, atb)
        val coeffs = List(4) { i -> s[i] / Math.pow(n, i.toDouble()) }
        var worst = 0.0
        for (ch in 0 until channels) {
            val fit = coeffs[0] + ch * (coeffs[1] + ch * (coeffs[2] + ch * coeffs[3]))
            worst = maxOf(worst, abs(fit - cal.energyKeV(0, ch.toDouble())))
        }
        return coeffs to worst
    }

    private fun solve4(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val m = Array(4) { r -> a[r].copyOf() + b[r] }
        for (c in 0 until 4) {
            val p = (c until 4).maxBy { abs(m[it][c]) }
            val t = m[c]; m[c] = m[p]; m[p] = t
            for (r in 0 until 4) if (r != c) {
                val f = m[r][c] / m[c][c]
                for (k in c..4) m[r][k] -= f * m[c][k]
            }
        }
        return DoubleArray(4) { m[it][4] / m[it][it] }
    }

    // ---- spectrum (A0/A1) ----------------------------------------------------------------------

    data class Segment(val source: Int, val offset: Int, val ratio: Int, val relative: IntArray) {
        val counts: LongArray get() = LongArray(relative.size) { relative[it].toLong() * ratio }
        val end: Int get() = offset + relative.size
    }

    fun parseSegment(f: Frame): Segment? {
        if (f.flag != FLAG_MC_QUERY && f.flag != FLAG_MC_UPLOAD) return null
        val p = f.payload
        if (p.size < 5 || (p.size - 5) % 2 != 0) return null
        val b = le(p)
        val source = p[0].toInt() and 0xFF
        val offset = b.getShort(1).toInt() and 0xFFFF
        val ratio = b.getShort(3).toInt() and 0xFFFF
        if (source > 2 || ratio < 1) return null
        val n = (p.size - 5) / 2
        if (offset + n > 4096 + MAX_MC_CHANNELS) return null
        return Segment(source, offset, ratio, IntArray(n) { b.getShort(5 + 2 * it).toInt() and 0xFFFF })
    }

    fun encodeSegment(s: Segment): ByteArray {
        val p = ByteArray(5 + 2 * s.relative.size)
        val b = le(p)
        p[0] = s.source.toByte(); b.putShort(1, s.offset.toShort()); b.putShort(3, s.ratio.toShort())
        s.relative.forEachIndexed { k, v -> b.putShort(5 + 2 * k, v.toShort()) }
        return p
    }

    sealed interface Assembly {
        data class Complete(val counts: LongArray) : Assembly
        data class Incomplete(val reason: String) : Assembly
    }

    /**
     * Joins fragments of one spectrum read. They may arrive in any order; exact duplicates are
     * ignored. A gap, a conflicting overlap, or a span that isn't 1024/2048/4096 channels (after
     * dropping 0xFFFF padding beyond the boundary in the last fragment) yields [Assembly.Incomplete]:
     * a partial spectrum is never published.
     */
    fun assemble(segments: Collection<Segment>, source: Int = SOURCE_GAMMA): Assembly {
        val segs = segments.filter { it.source == source }.distinctBy { Triple(it.offset, it.ratio, it.relative.toList()) }.sortedBy { it.offset }
        if (segs.isEmpty()) return Assembly.Incomplete("no fragments")
        var end = 0
        for (s in segs) {
            if (s.offset > end) return Assembly.Incomplete("gap at channel $end")
            if (s.offset < end) return Assembly.Incomplete("overlapping fragments at channel ${s.offset}")
            end = s.end
        }
        val last = segs.last()
        val size = SPECTRUM_SIZES.firstOrNull { b ->
            b <= end && b >= last.offset && (b until end).all { last.relative[it - last.offset] == 0xFFFF }
        } ?: return Assembly.Incomplete("span of $end channels is not 1024/2048/4096")
        val out = LongArray(size)
        for (s in segs) {
            val counts = s.counts
            for (k in counts.indices) { val ch = s.offset + k; if (ch < size) out[ch] = counts[k] }
        }
        return Assembly.Complete(out)
    }
}
