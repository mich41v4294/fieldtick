package app.fieldtick.detector.raysid

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.MatchConfidence
import app.fieldtick.detector.NordicUart
import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.raysid.RaysidProtocol.hex
import app.fieldtick.detector.raysid.RaysidProtocol.toHex
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

/**
 * Golden vectors. "Documented" = bytes/values printed in the raysid-app documentation;
 * "LuRaCs" = derived by hand from the LuRaCs encoder; "hand-constructed" = built for this test
 * from the documented layouts (no capture exists yet; replace with captures when available).
 */
class RaysidProtocolTest {

    // ---- outbound ------------------------------------------------------------------------------

    @Test
    fun helloIsAWrappedPing_documented() {
        // CRC1 = 0x17640012 + 0x00008F20 = 0x17648F32, CRC2 = 0xEE, size 14.
        assertThat(RaysidProtocol.crc1(hex("12 00 64 17 20 8F"))).isEqualTo(0x17648F32L)
        assertThat(RaysidProtocol.ping(RaysidProtocol.TAB_CPS, 0x6417208FL).toHex()).isEqualTo(RaysidProtocol.HELLO.toHex())
        assertThat(RaysidProtocol.HELLO.toHex()).isEqualTo("FF EE EE 17 64 8F 32 12 00 64 17 20 8F 0E")
        assertThat(RaysidProtocol.unwrap(RaysidProtocol.HELLO)!!.toHex()).isEqualTo("12 00 64 17 20 8F")
    }

    @Test
    fun spectrumRequest_LuRaCs() {
        assertThat(RaysidProtocol.spectrumRequest(0, 1799).toHex()).isEqualTo("FF 9E EE 07 00 00 46 3E 00 00 07 08 0D")
    }

    @Test
    fun pingCarriesTabAndBigEndianTime() {
        // LuRaCs example payload: tab 0, t = 1700000000 → 12 00 65 53 F1 00.
        assertThat(RaysidProtocol.pingPayload(0, 1_700_000_000L).toHex()).isEqualTo("12 00 65 53 F1 00")
        val p = RaysidProtocol.ping(RaysidProtocol.TAB_SPECTRUM, 1_798_027_200L)
        assertThat(p.size).isEqualTo(14)
        assertThat(RaysidProtocol.unwrap(p)!![1].toInt()).isEqualTo(1)
    }

    @Test
    fun resetEncodesEnergyRange_LuRaCs() {
        assertThat(RaysidProtocol.unwrap(RaysidProtocol.reset(RaysidProtocol.EnergyRange.MID))!!.toHex()).isEqualTo("10 04")
        assertThat(RaysidProtocol.unwrap(RaysidProtocol.reset(RaysidProtocol.EnergyRange.LOW))!!.toHex()).isEqualTo("10 08")
    }

    @Test
    fun unwrapRejectsCorruption() {
        val p = RaysidProtocol.HELLO.copyOf()
        p[8] = (p[8] + 1).toByte()
        assertThat(RaysidProtocol.unwrap(p)).isNull()
        assertThat(RaysidProtocol.unwrap(RaysidProtocol.HELLO.copyOf(13))).isNull()
    }

    // ---- scalars ---------------------------------------------------------------------------------

    @Test
    fun unpackValue_documented() {
        assertThat(RaysidProtocol.unpackValue(1234)).isEqualTo(1234)
        assertThat(RaysidProtocol.unpackValue(6500)).isEqualTo(5000)
        assertThat(RaysidProtocol.unpackValue(12100)).isEqualTo(10000)
        assertThat(RaysidProtocol.unpackValue(6042)).isEqualTo(420) // LuRaCs helper example
        assertThat(RaysidProtocol.unpackValue(65535)).isEqualTo(5535L * 10_000_000_000L)
        for (v in listOf(0, 1, 5999, 6000, 6001, 30000, 59999)) {
            assertThat(RaysidProtocol.unpackValue(RaysidProtocol.packValue(RaysidProtocol.unpackValue(v))!!)).isEqualTo(RaysidProtocol.unpackValue(v))
        }
    }

    // ---- inbound frames ------------------------------------------------------------------------------

    /** Hand-constructed: v = 6500 (cps 8.33) and v = 12100 (0.1667 µSv/h), checksum computed by hand. */
    private val cpsGolden = hex("0C 17 00 64 19 01 44 2F 00 01 21 21 0C")

    @Test
    fun cpsFrame_handConstructed() {
        assertThat(RaysidProtocol.cpsChecksumOk(cpsGolden)).isTrue()
        val c = RaysidProtocol.parseCps(cpsGolden)!!
        assertThat(c.cps).isWithin(1e-9).of(5000 / 600.0)
        assertThat(c.doseRateMicroSvH).isWithin(1e-9).of(10000 / 60000.0)
        assertThat(c.overload).isFalse()
        // The encoder writes the canonical form (v = 5000 rather than 6500 = 500·10¹) of the same values.
        val enc = RaysidProtocol.encodeCps(5000 / 600.0, 10000 / 60000.0)
        assertThat(enc.toHex()).isEqualTo("0C 17 00 88 13 01 58 1B 00 01 1F D1 0C")
        assertThat(RaysidProtocol.parseCps(enc)!!.copy(fields = emptyMap())).isEqualTo(c.copy(fields = emptyMap()))
        // a flipped compared byte fails
        val bad = cpsGolden.copyOf().also { it[10] = 0x22 }
        assertThat(RaysidProtocol.cpsChecksumOk(bad)).isFalse()
    }

    @Test
    fun cpsTwelveFieldFrameAndOverload_handConstructed() {
        // 12 fields (frame > 20 bytes): codes 0..11; only 0 and 1 are used.
        val f = ByteArray(43)
        f[0] = 42; f[1] = 0x17
        for (k in 0 until 12) { f[2 + 3 * k] = k.toByte(); f[3 + 3 * k] = (100 + k).toByte() }
        val c = RaysidProtocol.parseCps(f)!!
        assertThat(c.fields.keys).containsExactlyElementsIn(0..11)
        assertThat(c.cps).isWithin(1e-9).of(100 / 600.0)
        assertThat(c.doseRateMicroSvH).isWithin(1e-9).of(101 / 60000.0)

        val o = ByteArray(19)
        o[0] = 18; o[1] = 0x17; o[5] = 1; o[14] = 2; o[18] = 18
        RaysidProtocol.sealCps(o)
        assertThat(RaysidProtocol.cpsChecksumOk(o)).isTrue()
        assertThat(RaysidProtocol.parseCps(o)!!.overload).isTrue()
        o[14] = 1
        assertThat(RaysidProtocol.parseCps(RaysidProtocol.sealCps(o))!!.overload).isFalse()
    }

    @Test
    fun implausibleCpsIsRejected() {
        val f = cpsGolden.copyOf()
        f[3] = 0xFF.toByte(); f[4] = 0xFF.toByte() // 5535·10^10 / 600 cps
        assertThat(RaysidProtocol.parseCps(f)).isNull()
        assertThat(RaysidProtocol.parseCps(ByteArray(5))).isNull()
    }

    @Test
    fun statusFrame_documentedTemperature() {
        // raw 1250 → 25.0 °C (documented example), battery 87 %.
        val s = RaysidProtocol.parseStatus(hex("05 02 E2 04 57 00"))!!
        assertThat(s.temperatureC).isWithin(1e-9).of(25.0)
        assertThat(s.batteryPct).isEqualTo(87)
        assertThat(s.ch239).isNull()
        // LuRaCs extended layout (hand-constructed)
        val e = RaysidProtocol.parseStatus(RaysidProtocol.encodeStatus(-5.5, 100, charging = true, ch239 = 945, avgCh239 = 941, stateFlags = 3))!!
        assertThat(e.temperatureC).isWithin(1e-9).of(-5.5)
        assertThat(e.batteryPct).isEqualTo(100)
        assertThat(e.byte6).isEqualTo(1)
        assertThat(e.ch239).isEqualTo(945)
        assertThat(e.avgCh239).isEqualTo(941)
        assertThat(e.stateFlags).isEqualTo(3)
        // documented validation: level > 100 or temperature outside −40…80 °C
        assertThat(RaysidProtocol.parseStatus(hex("05 02 E2 04 65 00"))).isNull()
        assertThat(RaysidProtocol.parseStatus(hex("05 02 6C 07 10 00"))).isNull() // 1900 → 90 °C
    }

    @Test
    fun metaFrame_LuRaCsLayout() {
        val m = RaysidProtocol.MetaPacket(123_456L, 600.0, 789L, 42L)
        assertThat(RaysidProtocol.parseMeta(RaysidProtocol.encodeMeta(m))).isEqualTo(m)
        assertThat(RaysidProtocol.parseMeta(ByteArray(16))).isNull()
    }

    // ---- compressed spectrum -------------------------------------------------------------------------

    /**
     * Hand-constructed ÷1 fragment at channel 100, initial value 1000, one block of every type:
     * type 0 ×3 (+1 −2 +7), type 1 ×2 (+100 −100), type 2 ×3 (+1000 −1000 +2047), type 3 ×1 (+30000),
     * type 4 (control 0x00, −33000).
     */
    @Test
    fun spectrumDecoderHandlesEveryBlockType_handConstructed() {
        val body = hex("03 1E 70 42 64 9C 83 3E 8C 18 7F F0 C1 30 75 00 18 7F FF")
        val f = hex("1D 30 64 00 E8 03 00") + body + ByteArray(4)
        f[f.size - 1] = 0x1D
        assertThat(f.size).isEqualTo(30)
        RaysidProtocol.sealSpectrumStyle(f)
        assertThat(RaysidProtocol.spectrumChecksumOk(f)).isTrue()
        val fr = RaysidProtocol.parseSpectrum(f)!!
        assertThat(fr.divisor).isEqualTo(1)
        assertThat(fr.firstFullChannel).isEqualTo(100)
        assertThat(fr.truncated).isFalse()
        assertThat(fr.values.map { it.toLong() })
            .containsExactly(1000L, 1001L, 999L, 1006L, 1106L, 1006L, 2006L, 1006L, 3053L, 33053L, 53L).inOrder()
    }

    @Test
    fun spectrumDivisorsSpreadValuesOverFullChannels_handConstructed() {
        // ÷3 at start channel 687 → compressed channel 229 → full channels 687…689 (documented example).
        val f = hex("0C 31 AF 02 2C 01 00 41 03") + ByteArray(4)
        f[f.size - 1] = 0x0C
        RaysidProtocol.sealSpectrumStyle(f)
        val fr = RaysidProtocol.parseSpectrum(f)!!
        assertThat(fr.firstCompressedChannel).isEqualTo(229)
        assertThat(fr.firstFullChannel).isEqualTo(687)
        assertThat(fr.values.toList()).containsExactly(100.0, 101.0).inOrder() // (300, 303) ÷ 3
        val asm = RaysidProtocol.SpectrumAssembler()
        asm.apply(fr)
        assertThat((687..692).map { asm.values[it] }).containsExactly(100.0, 100.0, 100.0, 101.0, 101.0, 101.0).inOrder()
        assertThat(asm.coveredChannels).isEqualTo(6)
        assertThat(asm.coarsestDivisor).isEqualTo(3)
    }

    @Test
    fun spectrumDecoderStopsAtTheChecksum() {
        // A type-3 block claiming 5 values in a frame that has room for 1.
        val f = hex("0D 30 00 00 0A 00 00 C5 01 00") + ByteArray(4)
        f[f.size - 1] = 0x0D
        val fr = RaysidProtocol.parseSpectrum(RaysidProtocol.sealSpectrumStyle(f))!!
        assertThat(fr.truncated).isTrue()
        assertThat(fr.values.toList()).containsExactly(10.0)
        assertThat(RaysidProtocol.parseSpectrum(hex("0D 30 08 07 00 00 00 00 00 00 00"))).isNull() // start 1800
    }

    @Test
    fun spectrumCodecRoundTripsIncludingFullFrames() {
        val rnd = Random(5)
        for (div in listOf(1, 3, 9)) {
            val n = (RaysidProtocol.FULL_CHANNELS + div - 1) / div
            val sums = LongArray(n) { (if (rnd.nextInt(10) == 0) rnd.nextLong(0, 900_000) else rnd.nextLong(0, 300)) * div }
            val frames = RaysidProtocol.encodeSpectrum(sums, div)
            assertThat(frames.all { it.size <= RaysidProtocol.MAX_FRAME }).isTrue()
            assertThat(frames.any { it[0].toInt() == 0 && it.size == 257 }).isTrue() // "0 means 256"
            val asm = RaysidProtocol.SpectrumAssembler()
            for (f in frames) {
                assertThat(RaysidProtocol.spectrumChecksumOk(f)).isTrue()
                assertThat(RaysidProtocol.frameSize(f[0].toInt() and 0xFF)).isEqualTo(f.size)
                asm.apply(RaysidProtocol.parseSpectrum(f)!!)
            }
            assertThat(asm.coveredChannels).isEqualTo(RaysidProtocol.FULL_CHANNELS)
            for (ch in 0 until RaysidProtocol.FULL_CHANNELS) assertThat(asm.values[ch]).isWithin(1e-6).of(sums[ch / div] / div.toDouble())
        }
    }

    // ---- framer ----------------------------------------------------------------------------------------

    private fun stream(): Pair<ByteArray, List<ByteArray>> {
        val frames = listOf(
            RaysidProtocol.encodeCps(12.5, 0.06),
            RaysidProtocol.encodeStatus(21.0, 55, charging = false),
            RaysidProtocol.encodeMeta(RaysidProtocol.MetaPacket(1, 2.0, 3, 4)),
        ) + RaysidProtocol.encodeSpectrum(LongArray(600) { it * 7L }, 1) + listOf(RaysidProtocol.encodeCps(13.0, 0.065))
        return frames.reduce { a, b -> a + b } to frames
    }

    private fun framesOf(out: List<FramerOutput>) = out.filterIsInstance<FramerOutput.Frame>().map { it.bytes.toHex() }

    @Test
    fun framerReassemblesAtEverySplit() {
        val (bytes, frames) = stream()
        for (chunk in listOf(1, 2, 3, 7, 20, 182, 244, 512)) {
            val framer = RaysidFramer()
            val out = bytes.toList().chunked(chunk).flatMap { framer.feed(it.toByteArray()) }
            assertThat(framesOf(out)).containsExactlyElementsIn(frames.map { it.toHex() }).inOrder()
            assertThat(out.filterIsInstance<FramerOutput.Discarded>()).isEmpty()
        }
    }

    @Test
    fun framerResynchronisesAfterGarbageAndTruncation() {
        val (bytes, frames) = stream()
        val framer = RaysidFramer()
        val garbage = Random(9).nextBytes(97)
        val truncatedCps = RaysidProtocol.encodeCps(99.0, 0.5).copyOf(7)
        val out = framer.feed(garbage) + framer.feed(truncatedCps) + bytes.toList().chunked(20).flatMap { framer.feed(it.toByteArray()) }
        // Every real frame after the noise still comes out (a false start can only delay, not eat, a checksummed frame).
        val got = framesOf(out)
        val cpsAndSpectra = frames.filter { it[1].toInt() == 0x17 || it[1].toInt() == 0x30 }.map { it.toHex() }
        assertThat(got).containsAtLeastElementsIn(cpsAndSpectra)
        assertThat(out.filterIsInstance<FramerOutput.Discarded>()).isNotEmpty()
    }

    @Test
    fun truncatedLongFrameDoesNotHoldBackLaterFrames() {
        val fragment = RaysidProtocol.encodeSpectrum(LongArray(1800) { 50L + it % 7 }, 1).first()
        assertThat(fragment.size).isEqualTo(257)
        val cps = (1..10).map { RaysidProtocol.encodeCps(10.0 + it, 0.05) }
        val bytes = fragment.copyOf(60) + cps.reduce { a, b -> a + b }
        assertThat(bytes.size).isLessThan(257)
        val framer = RaysidFramer()
        val out = bytes.toList().chunked(20).flatMap { framer.feed(it.toByteArray()) }
        assertThat(framesOf(out)).containsExactlyElementsIn(cps.map { it.toHex() }).inOrder()
        assertThat(out.filterIsInstance<FramerOutput.Discarded>().sumOf { it.bytes.size }).isEqualTo(60)
    }

    @Test
    fun framerKeepsUnknownTypesAligned() {
        val unknown = hex("05 03 01 02 03 05")
        val framer = RaysidFramer()
        val first = framer.feed(unknown)
        assertThat(framesOf(first)).isEmpty() // waits for the next frame's start as confirmation
        val out = first + framer.feed(cpsGolden)
        assertThat(framesOf(out)).containsExactly(unknown.toHex(), cpsGolden.toHex()).inOrder()
    }

    // ---- advertisement ---------------------------------------------------------------------------------

    @Test
    fun matcherNeedsTheRaysidName() {
        val m = RaysidDriver().matcher
        val issc = listOf(RaysidProtocol.SERVICE)
        assertThat(m.match(Advertisement("a", "Raysid 01234", issc))).isEqualTo(MatchConfidence.NAME_AND_SERVICE)
        assertThat(m.match(Advertisement("a", "RAYSID"))).isEqualTo(MatchConfidence.NAME)
        // the Microchip Transparent UART service is shared by many products: alone it claims nothing
        assertThat(m.match(Advertisement("a", "BM70-Thermometer", issc))).isEqualTo(MatchConfidence.NONE)
        assertThat(m.match(Advertisement("a", null, issc))).isEqualTo(MatchConfidence.NONE)
        assertThat(m.match(Advertisement("a", "ESP32-UART", listOf(NordicUart.SERVICE)))).isEqualTo(MatchConfidence.NONE)
        assertThat(m.serviceUuids).isEmpty()
    }
}
