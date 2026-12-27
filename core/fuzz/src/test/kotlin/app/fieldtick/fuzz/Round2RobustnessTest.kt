package app.fieldtick.fuzz

import app.fieldtick.adb.AdbPairing
import app.fieldtick.group.transport.lan.FrameException
import app.fieldtick.group.transport.lan.LanFraming
import app.fieldtick.qr.FindLink
import app.fieldtick.qr.QrDecoder
import app.fieldtick.qr.QrEncoder
import app.fieldtick.safecast.data.SafecastJson
import app.fieldtick.zhava.data.ZhavaJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.util.Random

/** Deterministic round-2 checks that coverage-guided fuzzing (inputs stay under 4 KiB) cannot reach: size, depth, geometry. */
class Round2RobustnessTest {
    private fun frame(len: Int) = byteArrayOf((len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte())

    @Test fun lanFrameLengthsAreCheckedBeforeAllocation() {
        for (len in intArrayOf(Int.MAX_VALUE, -1, Int.MIN_VALUE, 34_001, 1 shl 30)) {
            assertThrows(FrameException::class.java) { LanFraming.Reader(ByteArrayInputStream(frame(len) + ByteArray(8))).read() }
        }
        assertThrows(EOFException::class.java) { LanFraming.Reader(ByteArrayInputStream(frame(10) + ByteArray(3))).read() }
        assertThrows(EOFException::class.java) { LanFraming.Reader(ByteArrayInputStream(byteArrayOf(0, 0, 1))).read() }
        assertNull(LanFraming.Reader(ByteArrayInputStream(ByteArray(0))).read())
        // a flood of keepalives is consumed without delivering anything
        assertNull(LanFraming.Reader(ByteArrayInputStream(ByteArray(4 * 100_000))).read())
        assertEquals(34_000, LanFraming.Reader(ByteArrayInputStream(frame(34_000) + ByteArray(34_000))).read()!!.size)
    }

    @Test fun adbPairingPacketLimits() {
        fun pkt(version: Int, type: Int, size: Int, body: Int) = byteArrayOf(version.toByte(), type.toByte()) + frame(size) + ByteArray(body)
        for (bad in listOf(pkt(2, 0, 4, 4), pkt(1, 0, 0, 0), pkt(1, 0, -1, 4), pkt(1, 0, Int.MAX_VALUE, 4), pkt(1, 0, 16_385, 4))) {
            assertThrows(IOException::class.java) { AdbPairing.readPacket(DataInputStream(ByteArrayInputStream(bad))) }
        }
        val (type, body) = AdbPairing.readPacket(DataInputStream(ByteArrayInputStream(pkt(1, 1, 16, 16))))
        assertEquals(1, type); assertEquals(16, body.size)
        assertNull(AdbPairing.decodePeerKey(ByteArray(0)))
        assertNull(AdbPairing.decodePeerKey(byteArrayOf(7, 65)))
        assertEquals("abc", AdbPairing.decodePeerKey(byteArrayOf(0, 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte())))
    }

    @Test fun qrSeedRoundTripAndHostilePlanes() {
        val link = FindLink.forUuid("0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f10")!!
        val m = QrEncoder.encode(link.toUri())
        val scale = 4; val q = 4; val side = (m.size + 2 * q) * scale
        val plane = ByteArray(side * side) { i -> if (m[(i % side) / scale - q, (i / side) / scale - q]) 0 else 255.toByte() }
        assertEquals(link.toUri(), QrDecoder.decode(plane, side, side))
        // padded rows and a short last row, as camera planes arrive
        val stride = side + 16
        val padded = ByteArray(stride * side - 16) { i -> val y = i / stride; val x = i % stride; if (x < side) plane[y * side + x] else 0 }
        assertEquals(link.toUri(), QrDecoder.decode(padded, side, side, stride))
        assertEquals(link.toUri(), QrDecoder.decode(ByteArray(plane.size) { (255 - (plane[it].toInt() and 0xFF)).toByte() }, side, side, tryInverted = true))
        // flat, noisy and 1-pixel planes never throw
        val rnd = Random(1)
        for ((w, h) in listOf(1 to 1, 1 to 4000, 4000 to 1, 640 to 480, 1920 to 1080)) {
            assertNull(QrDecoder.decode(ByteArray(w * h), w, h, tryInverted = true))
            assertNull(QrDecoder.decode(ByteArray(w * h) { 255.toByte() }, w, h, tryInverted = true))
            QrDecoder.decode(ByteArray(w * h).also { rnd.nextBytes(it) }, w, h, tryInverted = true)
        }
    }

    /** CachedLoader parses behind runCatching (Throwable), but a 100k-deep body must still fail fast, not hang. */
    @Test fun deepAndHugeCommunityJson() {
        val deep = "[".repeat(100_000) + "]".repeat(100_000)
        val deepObj = "{\"a\":".repeat(50_000) + "1" + "}".repeat(50_000)
        for (t in listOf(deep, deepObj, "[" + "1,".repeat(500_000) + "1]", "{\"points\":[" + "{\"id\":1,\"lat\":50,\"lng\":12,\"value\":1},".repeat(50_000) + "{}]}")) {
            val start = System.nanoTime()
            runCatching { ZhavaJson.points(t); ZhavaJson.areas(t); ZhavaJson.stations(t); SafecastJson.measurements(t) }
                .onFailure { assert(it is Exception || it is StackOverflowError) { it.toString() } }
            assert((System.nanoTime() - start) / 1_000_000 < 20_000) { "slow" }
        }
        assertNotNull(ZhavaJson.points("""[{"id":1,"lat":50,"lng":12,"value":1}]""").firstOrNull())
    }
}
