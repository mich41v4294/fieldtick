package app.fieldtick.detector.scinticore

import app.fieldtick.detector.framing.Checksums
import app.fieldtick.detector.framing.LengthFieldFramer
import app.fieldtick.detector.framing.StreamFramer

/**
 * PLACEHOLDER wire protocol, invented for the skeleton. TODO(spec): replace every constant and
 * layout here with the ScintiCore spec; keep the shape (encode/decode/parse functions, pure, tested).
 *
 * Frame: `A5 5A | type u8 | len u16 LE | payload[len] | crc8(SMBUS) over everything before it`.
 * Device → app: INFO (reply), ACK (reply, payload = request type), MEASUREMENT and STATUS (pushed).
 * App → device: GET_INFO, BEEP, SET_TIME.
 */
object ScintiCoreProtocol {
    val SYNC = byteArrayOf(0xA5.toByte(), 0x5A)
    const val HEADER = 5

    const val T_GET_INFO = 0x01
    const val T_BEEP = 0x10
    const val T_SET_TIME = 0x11
    const val T_INFO = 0x81
    const val T_ACK = 0x7F
    const val T_MEASUREMENT = 0x20
    const val T_STATUS = 0x21
    val REPLY_TYPES = setOf(T_INFO, T_ACK)

    /** TODO(spec): measurement period. */
    const val NOMINAL_INTERVAL_MS = 1_000L
    const val REPLY_TIMEOUT_MS = 3_000L
    const val MAX_PAYLOAD = 512

    class Frame(val type: Int, val payload: ByteArray)

    data class Info(val model: String, val serial: String, val firmware: String, val hardware: String?)
    data class Measurement(val counts: Long, val intervalMs: Long)
    data class Status(val batteryPct: Int?, val temperatureC: Double?)

    fun newFramer(): StreamFramer = LengthFieldFramer(
        sync = SYNC, lengthOffset = 3, lengthSize = 2, lengthAdjust = 1, maxFrame = HEADER + MAX_PAYLOAD + 1,
        validate = { f -> Checksums.crc8(f, 0, f.size - 1) == (f.last().toInt() and 0xFF) },
    )

    fun encode(type: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(payload.size <= MAX_PAYLOAD)
        val head = byteArrayOf(SYNC[0], SYNC[1], type.toByte(), payload.size.toByte(), (payload.size ushr 8).toByte())
        val body = head + payload
        return body + Checksums.crc8(body).toByte()
    }

    /** A validated frame from the framer → typed frame; null if inconsistent. */
    fun decode(frame: ByteArray): Frame? {
        if (frame.size < HEADER + 1) return null
        val len = (frame[3].toInt() and 0xFF) or ((frame[4].toInt() and 0xFF) shl 8)
        if (frame.size != HEADER + len + 1) return null
        return Frame(frame[2].toInt() and 0xFF, frame.copyOfRange(HEADER, HEADER + len))
    }

    /** INFO payload: ASCII `model;serial;firmware[;hardware]`. TODO(spec). */
    fun parseInfo(p: ByteArray): Info? {
        val parts = String(p, Charsets.US_ASCII).split(';')
        if (parts.size < 3 || parts.take(3).any { it.isBlank() }) return null
        return Info(parts[0].trim(), parts[1].trim(), parts[2].trim(), parts.getOrNull(3)?.trim()?.ifBlank { null })
    }

    fun encodeInfo(i: Info) = listOfNotNull(i.model, i.serial, i.firmware, i.hardware).joinToString(";").toByteArray(Charsets.US_ASCII)

    /** MEASUREMENT payload: `u32 counts LE, u16 interval ms LE`. TODO(spec). */
    fun parseMeasurement(p: ByteArray): Measurement? {
        if (p.size != 6) return null
        val counts = u32(p, 0)
        val interval = ((p[4].toInt() and 0xFF) or ((p[5].toInt() and 0xFF) shl 8)).toLong()
        if (interval <= 0) return null
        return Measurement(counts, interval)
    }

    fun encodeMeasurement(m: Measurement) = u32(m.counts) + byteArrayOf(m.intervalMs.toByte(), (m.intervalMs ushr 8).toByte())

    /** STATUS payload: `u8 battery % (0xFF = n/a), i16 temperature centi-°C LE (0x8000 = n/a)`. TODO(spec). */
    fun parseStatus(p: ByteArray): Status? {
        if (p.size != 3) return null
        val b = p[0].toInt() and 0xFF
        val t = ((p[1].toInt() and 0xFF) or (p[2].toInt() shl 8)).toShort().toInt()
        return Status(b.takeIf { it <= 100 }, t.takeIf { it != Short.MIN_VALUE.toInt() }?.let { it / 100.0 }?.takeIf { it in -60.0..120.0 })
    }

    fun encodeStatus(s: Status): ByteArray {
        val t = s.temperatureC?.let { (it * 100).toInt() } ?: Short.MIN_VALUE.toInt()
        return byteArrayOf((s.batteryPct ?: 0xFF).toByte(), t.toByte(), (t ushr 8).toByte())
    }

    fun u32(v: Long) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
    fun u32(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)
}
