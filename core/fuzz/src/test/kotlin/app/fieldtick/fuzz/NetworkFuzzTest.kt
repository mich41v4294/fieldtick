package app.fieldtick.fuzz

import app.fieldtick.adb.AdbPairing
import app.fieldtick.group.transport.lan.FrameException
import app.fieldtick.group.transport.lan.LanBeacon
import app.fieldtick.group.transport.lan.LanFraming
import app.fieldtick.group.transport.lan.LanHello
import app.fieldtick.group.transport.lan.parsePeerId
import app.fieldtick.group.transport.nearby.EndpointInfo
import app.fieldtick.integration.schema.AlarmEvent
import app.fieldtick.integration.schema.AlarmEventKind
import app.fieldtick.integration.schema.DetectorPayload
import app.fieldtick.integration.schema.FindEvent
import app.fieldtick.integration.schema.IntegrationJson
import app.fieldtick.integration.schema.LocationPayload
import app.fieldtick.integration.schema.LocationSource
import app.fieldtick.integration.schema.PrivacyOptions
import app.fieldtick.integration.schema.ReadingEvent
import app.fieldtick.integration.schema.SensorKind
import app.fieldtick.integration.schema.SessionEvent
import app.fieldtick.integration.schema.SessionEventKind
import app.fieldtick.integration.schema.WireAlarmLevel
import app.fieldtick.integration.schema.WireLinkState
import app.fieldtick.integration.schema.WireTrend
import app.fieldtick.qr.FindLink
import app.fieldtick.qr.LabelId
import app.fieldtick.qr.QrDecoder
import app.fieldtick.safecast.data.SafecastJson
import app.fieldtick.zhava.data.ZhavaJson
import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException

/**
 * Round 2: QR decoding, community-service JSON (Safecast, Zhava), the MQTT / local-broadcast payload writer, the LAN
 * link framing and discovery tags, the Nearby endpoint tag and the ADB pairing packet reader (no TLS).
 *
 * The community parsers run behind `runCatching` in CachedLoader, so a typed failure means any [SerializationException] or
 * [IllegalArgumentException] (never NumberFormatException, see [Fz]); anything else (an Error, an IndexOutOfBounds, a
 * ClassCastException) is reported.
 */
class NetworkFuzzTest {
    private val json = arrayOf<Class<out Throwable>>(SerializationException::class.java, IllegalArgumentException::class.java)

    private fun text(data: ByteArray) = String(data, Charsets.UTF_8)

    /**
     * Layout: `[width-1][height-1][flags: bit0 invert, bits1-3 extra stride][luminance...]`. A valid QR code only decodes
     * after mutations of the checked-in seed, so the decode paths (finder patterns, alignment, Reed-Solomon, charset) are
     * reached through the seed and the geometry is always valid (decode() rejects a bad plane by contract).
     */
    @FuzzTest(maxDuration = "60s")
    fun qrDecode(data: ByteArray) {
        if (data.size < 3) return
        val w = (data[0].toInt() and 0xFF) + 1
        val h = (data[1].toInt() and 0xFF) + 1
        val flags = data[2].toInt() and 0xFF
        val stride = w + ((flags shr 1) and 7) * 3
        val luma = data.copyOfRange(3, data.size)
        val text = Fz.run(IllegalArgumentException::class.java) { QrDecoder.decode(luma, w, h, stride, tryInverted = flags and 1 != 0) }
        // Whatever a camera frame decodes to is untrusted text that goes straight to the deep-link / label parsers.
        if (text != null) { FindLink.parse(text); LabelId.normalize(text) }
    }

    /** Text from a scanned QR / deep link / typed label field. */
    @FuzzTest(maxDuration = "60s")
    fun qrPayloadText(data: ByteArray) {
        val t = text(data)
        Fz.run {
            val link = FindLink.parse(t)
            if (link != null) {
                // a parsed link must round-trip through its own URI
                check(FindLink.parse(link.toUri()) == link) { "FindLink does not round-trip: $link" }
                check(FindLink.isValidUuid(link.uuid))
            }
            FindLink.forUuid(t)
            val label = LabelId.normalize(t)
            if (label != null) {
                check(LabelId.normalize(label) == label) { "normalize is not idempotent" }
                check(LabelId.fromBits(LabelId.toBits(label)!!) == label) { "label bits do not round-trip" }
            }
            LabelId.toBits(t); LabelId.fromUuid(t); LabelId.matches(t, t); LabelId.findByLabel(t, listOf(t))
        }
    }

    @FuzzTest(maxDuration = "60s")
    fun safecastJson(data: ByteArray) {
        val t = text(data)
        Fz.run(*json) {
            SafecastJson.measurements(t); SafecastJson.singleMeasurement(t)
            SafecastJson.importHits(t)
            val meta = SafecastJson.import(t)
            SafecastJson.routeDetail(1L, t, meta)
            SafecastJson.time(t)
        }
    }

    @FuzzTest(maxDuration = "60s")
    fun zhavaJson(data: ByteArray) {
        val t = text(data)
        Fz.run(*json) { ZhavaJson.points(t); ZhavaJson.stations(t); ZhavaJson.routes(t); ZhavaJson.areas(t); ZhavaJson.search(t) }
        Fz.run(*json) { ZhavaJson.pointDetail(t, 1L); ZhavaJson.routeDetail(t, 1L) }
        Fz.run(*json) { ZhavaJson.stationHistory(t, 1L); ZhavaJson.spectrum(t, 1L) }
        Fz.run(*json) { ZhavaJson.plainText(t); ZhavaJson.time(JsonPrimitive(t)); ZhavaJson.time(JsonNull) }
    }

    /** The reading/alarm/session/find payloads the MQTT publisher and the local broadcast emit: always valid JSON, never NaN/Infinity. */
    @FuzzTest(maxDuration = "60s")
    fun integrationPayload(d: FuzzedDataProvider) {
        fun dbl(): Double = when (d.consumeInt(0, 9)) {
            0 -> Double.NaN; 1 -> Double.POSITIVE_INFINITY; 2 -> Double.NEGATIVE_INFINITY; 3 -> -0.0; 4 -> Double.MAX_VALUE
            5 -> Double.MIN_VALUE; else -> d.consumeDouble()
        }
        fun odd(): Double? = if (d.consumeBoolean()) null else dbl()
        val detector = DetectorPayload(
            d.consumeString(24), d.consumeString(24), d.consumeString(24), SensorKind.entries[d.consumeInt(0, SensorKind.entries.size - 1)],
            if (d.consumeBoolean()) d.consumeString(24) else null, if (d.consumeBoolean()) d.consumeString(24) else null, d.consumeBoolean(),
        )
        val location = if (d.consumeBoolean()) {
            LocationPayload(dbl(), dbl(), odd(), odd(), if (d.consumeBoolean()) LocationSource.entries[0] else null, if (d.consumeBoolean()) d.consumeInt() else null)
        } else null
        val ts = d.consumeLong()
        val session = if (d.consumeBoolean()) d.consumeLong() else null
        val event = when (d.consumeInt(0, 3)) {
            0 -> ReadingEvent(
                ts, odd(), odd(), d.consumeBoolean(), odd(), odd(), dbl(), odd(), odd(), odd(), WireTrend.entries[d.consumeInt(0, WireTrend.entries.size - 1)],
                WireAlarmLevel.entries[d.consumeInt(0, WireAlarmLevel.entries.size - 1)], WireLinkState.entries[d.consumeInt(0, WireLinkState.entries.size - 1)],
                d.consumeBoolean(), if (d.consumeBoolean()) d.consumeInt() else null, if (d.consumeBoolean()) d.consumeBoolean() else null, odd(), detector, location, session,
            )
            1 -> AlarmEvent(
                ts, AlarmEventKind.entries[d.consumeInt(0, AlarmEventKind.entries.size - 1)], WireAlarmLevel.entries[d.consumeInt(0, WireAlarmLevel.entries.size - 1)],
                null, d.consumeString(24), d.consumeBoolean(), d.consumeBoolean(), d.consumeString(64), odd(), d.consumeBoolean(), odd(), odd(), odd(), detector, location, session,
            )
            2 -> SessionEvent(
                ts, SessionEventKind.entries[d.consumeInt(0, SessionEventKind.entries.size - 1)], d.consumeLong(), if (d.consumeBoolean()) d.consumeLong() else null,
                d.consumeInt(), dbl(), dbl(), dbl(), dbl(), detector, location,
            )
            else -> FindEvent(ts, d.consumeLong(), dbl(), dbl(), odd(), if (d.consumeBoolean()) d.consumeString(64) else null, detector, location, session, d.consumeBoolean())
        }
        val privacy = PrivacyOptions(d.consumeBoolean(), d.consumeBoolean(), d.consumeInt(-10, 100_000))
        Fz.run(IllegalArgumentException::class.java) {
            val out = IntegrationJson.encode(event, privacy, pretty = d.consumeBoolean())
            val parsed = Json.parseToJsonElement(out) // must be valid JSON whatever the strings and numbers were
            checkFinite(parsed)
        }
    }

    private fun checkFinite(e: kotlinx.serialization.json.JsonElement) {
        when (e) {
            is kotlinx.serialization.json.JsonObject -> e.values.forEach(::checkFinite)
            is kotlinx.serialization.json.JsonArray -> e.forEach(::checkFinite)
            is JsonPrimitive -> if (!e.isString && e !is JsonNull && e.content != "true" && e.content != "false") {
                val v = e.content.toDoubleOrNull()
                check(v != null && v.isFinite()) { "non-finite or non-numeric bare value in payload: ${e.content}" }
            }
        }
    }

    /** LAN link: the u32-length frame stream a stranger on the local network controls. */
    @FuzzTest(maxDuration = "60s")
    fun lanFrames(data: ByteArray) {
        Fz.run(IOException::class.java) {
            val r = LanFraming.Reader(ByteArrayInputStream(data), maxFrame = 4096)
            var total = 0L
            while (true) {
                val f = r.read() ?: break
                check(f.isNotEmpty() && f.size <= 4096) { "frame size ${f.size}" }
                total += f.size
                check(total <= data.size) { "frames carry more bytes than the stream" }
            }
        }
        // Same stream, delivered one byte at a time: the reader must give the same answer regardless of chunking.
        val whole = collect(data, chunk = Int.MAX_VALUE)
        val trickle = collect(data, chunk = 1)
        check(whole == trickle) { "frame decoding depends on read chunking: $whole vs $trickle" }
    }

    private fun collect(data: ByteArray, chunk: Int): String {
        val src = object : java.io.InputStream() {
            var pos = 0
            override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= data.size) return -1
                val n = minOf(len, chunk, data.size - pos)
                System.arraycopy(data, pos, b, off, n); pos += n
                return n
            }
        }
        val out = StringBuilder()
        try {
            val r = LanFraming.Reader(src, 4096)
            while (true) { val f = r.read() ?: break; out.append(f.size).append(',').append(f.contentHashCode()).append(';') }
        } catch (e: FrameException) { out.append("frame") } catch (e: IOException) { out.append("io") }
        return out.toString()
    }

    @FuzzTest(maxDuration = "60s")
    fun lanAndNearbyTags(data: ByteArray) {
        Fz.run {
            LanHello.parse(data)?.let { check(it.encode().contentEquals(data)) { "LanHello does not round-trip" } }
            LanBeacon.parse(data)?.let { check(it.encode().contentEquals(data)) { "LanBeacon does not round-trip" } }
            LanBeacon.parse(data, length = data.size / 2)
            EndpointInfo.parse(data)?.let { check(it.encode().contentEquals(data)) { "EndpointInfo does not round-trip" } }
            parsePeerId(text(data))
        }
    }

    /** ADB wireless pairing packets and the peer-info blob (the plaintext after AES-GCM), without TLS. */
    @FuzzTest(maxDuration = "60s")
    fun adbPairingPacket(data: ByteArray) {
        Fz.run(IOException::class.java) {
            val s = DataInputStream(ByteArrayInputStream(data))
            repeat(3) { AdbPairing.readPacket(s) }
        }
        Fz.run { AdbPairing.decodePeerKey(data) }
    }
}
