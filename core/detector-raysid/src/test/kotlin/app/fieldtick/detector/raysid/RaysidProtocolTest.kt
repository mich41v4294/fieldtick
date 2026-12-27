package app.fieldtick.detector.raysid

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.MatchConfidence
import app.fieldtick.detector.NordicUart
import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.raysid.RaysidProtocol.EnergyRange
import app.fieldtick.detector.raysid.RaysidProtocol.hex
import app.fieldtick.detector.raysid.RaysidProtocol.toHex
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

/**
 * Golden vectors, each labelled with its provenance:
 * - "captured"   = bytes recorded from a real Raysid (Vit882 btsnoop/debug log, 13–14 Oct 2026);
 * - "API.md"     = the manufacturer's protocol reference (raysid.com/api, 2026-11-09);
 * - "Vit882"     = command frames printed in Vit882's RAYSID-PROTOCOL.md (used on real hardware);
 * - "raysid-app" / "LuRaCs" = bytes or values from those clients' documentation/encoders;
 * - "hand-constructed" = built for this test from the documented layouts (no capture exists).
 */
class RaysidProtocolTest {

    // ---- outbound ------------------------------------------------------------------------------

    @Test
    fun helloIsAWrappedPing_raysidApp() {
        // CRC1 = 0x17640012 + 0x00008F20 = 0x17648F32, CRC2 = 0xEE, size 14.
        assertThat(RaysidProtocol.crc1(hex("12 00 64 17 20 8F"))).isEqualTo(0x17648F32L)
        assertThat(RaysidProtocol.ping(RaysidProtocol.TAB_CPS, 0x6417208FL).toHex()).isEqualTo(RaysidProtocol.HELLO.toHex())
        assertThat(RaysidProtocol.unwrap(RaysidProtocol.HELLO)!!.toHex()).isEqualTo("12 00 64 17 20 8F")
    }

    @Test
    fun commandFrames_Vit882() {
        // Printed in RAYSID-PROTOCOL.md §3 and sent to a real Raysid by the Garmin app.
        assertThat(RaysidProtocol.command(0x16, 0x0A).toHex()).isEqualTo("FF EE EE 00 00 0A 16 16 0A 0A")
        assertThat(RaysidProtocol.settingsRequest().toHex()).isEqualTo("FF EE EE 00 00 01 1B 1B 01 0A")
    }

    @Test
    fun alarmLevelAndSwitchCommands_APImd() {
        // API.md §7.1: 13 00 05 = 5 cps, 13 13 88 = 5000 cps, 14 00 14 = 20 µR/h = 0.20 µSv/h.
        fun body(p: ByteArray) = RaysidProtocol.unwrap(p)!!.toHex()
        assertThat(body(RaysidProtocol.word(RaysidProtocol.C_ALARM1_LEVEL, 5))).isEqualTo("13 00 05")
        assertThat(body(RaysidProtocol.word(RaysidProtocol.C_ALARM1_LEVEL, 5000))).isEqualTo("13 13 88")
        assertThat(body(RaysidProtocol.word(RaysidProtocol.C_ALARM2_LEVEL, 20))).isEqualTo("14 00 14")
        // §7.3 / Appendix A switches; 03, 17 and 18 also in Vit882's captures, all but 41 in nullt3r.
        assertThat(body(RaysidProtocol.flag(RaysidProtocol.C_TICK_BUZZER, false))).isEqualTo("03 00")
        assertThat(body(RaysidProtocol.flag(RaysidProtocol.C_ALARM1_ENABLE, true))).isEqualTo("17 01")
        assertThat(body(RaysidProtocol.flag(RaysidProtocol.C_ALARM2_ENABLE, false))).isEqualTo("18 00")
        assertThat(body(RaysidProtocol.flag(RaysidProtocol.C_ALARM2_VIBRATION, true))).isEqualTo("0A 01")
        assertThat(body(RaysidProtocol.doseReset())).isEqualTo("41")
        assertThat(body(RaysidProtocol.versionRequest())).isEqualTo("1F 00")
        // 10 range: LuRaCs LOW/MID/HIGH = 8/4/2 = API.md opamp "1k/2k/3k"
        assertThat(body(RaysidProtocol.spectrumRestart(EnergyRange.MID))).isEqualTo("10 04")
        assertThat(body(RaysidProtocol.spectrumRestart(EnergyRange.LOW))).isEqualTo("10 08")
        assertThat(body(RaysidProtocol.spectrumRestart(EnergyRange.HIGH))).isEqualTo("10 02")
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
        assertThat(RaysidProtocol.unpackValue(8311)).isEqualTo(23110) // Vit882's worked example
        assertThat(RaysidProtocol.unpackValue(65535)).isEqualTo(5535L * 10_000_000_000L)
        for (v in listOf(0, 1, 5999, 6000, 6001, 30000, 59999)) {
            assertThat(RaysidProtocol.unpackValue(RaysidProtocol.packValue(RaysidProtocol.unpackValue(v))!!)).isEqualTo(RaysidProtocol.unpackValue(v))
        }
    }

    // ---- inbound frames ------------------------------------------------------------------------------

    /** Captured (Vit882, 14 Oct 2026): a 12-byte 0x17 frame, blocks 0 and 1, flags 00. */
    private val capturedCps = hex("0C 17 00 77 20 01 6E 1A 00 01 2D 15")

    @Test
    fun capturedCpsFrameSettlesTheFrameModelAndScaling_captured() {
        // Size counts the whole frame, checksum included: no trailing byte inside the frame.
        assertThat(RaysidProtocol.frameSize(capturedCps[0].toInt())).isEqualTo(capturedCps.size)
        // Checksum: XOR of 3-byte groups (first byte most significant) stored LSB first.
        assertThat(RaysidProtocol.xor3(capturedCps, 0, 9)).isEqualTo(0x152D01)
        assertThat(RaysidProtocol.checksumOk(capturedCps)).isTrue()
        val c = RaysidProtocol.parseCps(capturedCps)!!
        // 0x2077 = 8311 → 23110 / 600 = 38.5 cps; 6766 → 7660 / 600 = 12.77 µR/h = 0.128 µSv/h (Vit882: matches the display).
        assertThat(c.cps).isWithin(1e-9).of(23110 / 600.0)
        assertThat(c.doseRateMicroSvH).isWithin(1e-9).of(7660 / 60_000.0)
        assertThat(c.flags).isEqualTo(0)
        assertThat(c.overload).isFalse()
        // The old model's two-lane CPS comparison (LuRaCs/raysid-app) is a subset of this check.
        val bad = capturedCps.copyOf().also { it[11] = 0x16 }
        assertThat(RaysidProtocol.checksumOk(bad)).isFalse()
    }

    @Test
    fun cpsEncoderRoundTripsAndFlagsFollowAPImd_handConstructed() {
        val enc = RaysidProtocol.encodeCps(38.5, 0.128)
        assertThat(enc.size).isEqualTo(12)
        assertThat(RaysidProtocol.checksumOk(enc)).isTrue()
        val c = RaysidProtocol.parseCps(enc)!!
        assertThat(c.cps).isWithin(0.01).of(38.5)
        assertThat(c.doseRateMicroSvH).isWithin(1e-4).of(0.128)
        // API.md §11: bit 0 = overload (values frozen, dropped here); other bits keep the values.
        assertThat(RaysidProtocol.parseCps(RaysidProtocol.encodeCps(1.0, 0.01, flags = 1))!!.let { it.overload to it.cps }).isEqualTo(true to null)
        assertThat(RaysidProtocol.parseCps(RaysidProtocol.encodeCps(1.0, 0.01, flags = 8))!!.cps).isWithin(1e-9).of(1.0)
        // a long frame with bar blocks 2…34 (API.md §11; Vit882 saw a 42-byte one)
        val long = RaysidProtocol.encodeCps(5.0, 0.03, extra = (2..12).associateWith { 10L * it })
        assertThat(long.size).isEqualTo(45)
        assertThat(RaysidProtocol.parseCps(long)!!.fields.keys).containsExactlyElementsIn(0..12)
        // a bars-only frame carries no reading
        val bars = RaysidProtocol.frame(RaysidProtocol.T_CPS, hex("05 64 00 00"))
        assertThat(RaysidProtocol.parseCps(bars)!!.cps).isNull()
    }

    @Test
    fun implausibleCpsIsRejected() {
        val f = capturedCps.copyOf()
        f[3] = 0xFF.toByte(); f[4] = 0xFF.toByte() // 5535·10^10 / 600 cps
        assertThat(RaysidProtocol.parseCps(RaysidProtocol.seal(f))!!.cps).isNull()
        assertThat(RaysidProtocol.parseCps(ByteArray(5))).isNull()
    }

    @Test
    fun statusFrame_APImdLayout_handConstructed() {
        // 27 bytes (nullt3r "type=1B02", Vit882 "typical 27 bytes"); temperature raw 1250 → 25.0 °C (raysid-app example).
        val body = ByteArray(22)
        body[0] = 0xE2.toByte(); body[1] = 0x04 // 1250
        body[2] = 87 // battery %, u16 LE (Vit882: percent, verified on the device)
        body[4] = 1 // charging (API.md, nullt3r, LuRaCs)
        body[5] = 0x93.toByte(); body[6] = 0 // 700 + 147 = 847
        body[7] = 0x6C; body[8] = 0x39 // 14700 / 100 + 700 = 847.0
        body[9] = 0x05 // temperature OK, spectrum stopped
        val f = RaysidProtocol.frame(RaysidProtocol.T_STATUS, body)
        assertThat(f.size).isEqualTo(27)
        val s = RaysidProtocol.parseStatus(f)!!
        assertThat(s.temperatureC).isWithin(1e-9).of(25.0)
        assertThat(s.batteryPct).isEqualTo(87)
        assertThat(s.charging).isTrue()
        assertThat(s.ch239).isEqualTo(847)
        assertThat(s.avgCh239).isWithin(1e-9).of(847.0)
        assertThat(s.stateFlags).isEqualTo(5)
        // byte 5 is the battery's high byte, so raysid-app's "byte 5 = charging" reads 0 here
        assertThat(f[5].toInt()).isEqualTo(0)
        // API.md §4.2's "battery ÷ 10" form is accepted when the raw value exceeds 100
        body[2] = 0x52; body[3] = 0x03 // 850 → 85 %
        assertThat(RaysidProtocol.parseStatus(RaysidProtocol.frame(RaysidProtocol.T_STATUS, body))!!.batteryPct).isEqualTo(85)
        // once latched by the connection, low values stay tenths too (55 → 5 %, not 55 %)
        body[2] = 55; body[3] = 0
        assertThat(RaysidProtocol.parseStatus(RaysidProtocol.frame(RaysidProtocol.T_STATUS, body), batteryInTenths = true)!!.batteryPct).isEqualTo(5)
        // round trip of the encoder used by the fake
        val e = RaysidProtocol.parseStatus(RaysidProtocol.encodeStatus(-5.5, 100, charging = false, ch239 = 845, avgCh239 = 846.25, stateFlags = 3))!!
        assertThat(e.temperatureC).isWithin(1e-9).of(-5.5)
        assertThat(e.charging).isFalse()
        assertThat(e.ch239).isEqualTo(845)
        assertThat(e.avgCh239).isWithin(1e-9).of(846.25)
        // implausible temperature (1900 → 90 °C)
        body[0] = 0x6C; body[1] = 0x07
        assertThat(RaysidProtocol.parseStatus(RaysidProtocol.frame(RaysidProtocol.T_STATUS, body))).isNull()
    }

    @Test
    fun metaFrame_APImdLayout() {
        val m = RaysidProtocol.MetaPacket(123_456L, 600.0, 789L, 42L)
        val f = RaysidProtocol.encodeMeta(m)
        assertThat(f.size).isEqualTo(20) // nullt3r "type=1401: 20 bytes"
        assertThat(RaysidProtocol.parseMeta(f)).isEqualTo(m)
        assertThat(RaysidProtocol.parseMeta(ByteArray(16))).isNull()
    }

    @Test
    fun settingsBlock_APImdLayout_handConstructed() {
        val raw = RaysidProtocol.Settings.defaults(EnergyRange.MID)
        raw[4] = 10 // divider 1:10 (Vit882's byte 4)
        raw[10] = 0x11 // both alarms on, no indicators (Vit882: bit 0x01 cps alarm, 0x10 dose alarm)
        raw[19] = 0x88.toByte(); raw[20] = 0x13 // alarm 1 = 5000 cps (LE when read, API.md §7.1)
        raw[21] = 0x14; raw[22] = 0 // alarm 2 = 20 µR/h
        raw[23] = 16
        val f = RaysidProtocol.encodeSettings(raw)
        assertThat(f.size).isEqualTo(32) // API.md "Size=32"; nullt3r "type=200A: 32 bytes"
        val s = RaysidProtocol.parseSettings(f)!!
        assertThat(s.ticksScale).isEqualTo(10)
        assertThat(s.alarm1On).isTrue()
        assertThat(s.alarm2On).isTrue()
        assertThat(s.alarm1Sound).isFalse()
        assertThat(s.alarm1LevelCps).isEqualTo(5000)
        assertThat(s.alarm2LevelMicroRh).isEqualTo(20)
        assertThat(s.energyRange).isEqualTo(EnergyRange.MID)
        assertThat(s.averaging).isEqualTo(16)
        assertThat(RaysidProtocol.parseSettings(f.copyOf(20))).isNull()
    }

    @Test
    fun doseVersionAndEventFrames_handConstructed() {
        // 0x06: API.md §15 "Size 11" counts type + payload, so the frame is 15 bytes (nullt3r reads bytes 4…11).
        val d = RaysidProtocol.encodeDose(360_000L, 86_400L)
        assertThat(d.size).isEqualTo(15)
        val dose = RaysidProtocol.parseDose(d)!!
        assertThat(dose.seconds).isEqualTo(86_400L)
        assertThat(dose.doseMicroSv).isWithin(1e-9).of(1.0) // 360000 / 3600 = 100 µR = 1 µSv (API.md scale)
        assertThat(dose.doseMicroSvAlternative).isWithin(1e-9).of(6.0) // nullt3r's scale: the disagreement
        // 0x11: the changelog writes versions as "1.4.9643"
        val v = RaysidProtocol.parseVersion(RaysidProtocol.encodeVersion(1, 4, 9645, 0x29A90001L))!!
        assertThat(v.version).isEqualTo("1.4.9645")
        assertThat(v.deviceId).isEqualTo("29A90001")
        assertThat(RaysidProtocol.parseVersion(RaysidProtocol.encodeVersion(200, 4, 1, 0))).isNull()
        // 0x22: Vit882 captured payloads 01 05 / 04 00 / 02 xx / 03 00; API.md: start / keep-alive / end / saved
        val e = RaysidProtocol.parseEvent(RaysidProtocol.encodeEvent(1, 5))!!
        assertThat(e).isEqualTo(RaysidProtocol.EventPacket(RaysidProtocol.EVENT_START, 5))
    }

    // ---- compressed spectrum -------------------------------------------------------------------------

    /**
     * Hand-constructed ÷1 fragment at channel 100, initial value 1000, one block of every type:
     * type 0 ×3 (+1 −2 +7), type 1 ×2 (+100 −100), type 2 ×3 (+1000 −1000 +2047), type 3 ×1 (+30000),
     * type 4 (control 0x00, −33000).
     */
    @Test
    fun spectrumDecoderHandlesEveryBlockType_handConstructed() {
        val body = hex("64 00 E8 03 00 03 1E 70 42 64 9C 83 3E 8C 18 7F F0 C1 30 75 00 18 7F FF")
        val f = RaysidProtocol.frame(RaysidProtocol.T_SPECTRUM_1, body)
        assertThat(RaysidProtocol.checksumOk(f)).isTrue()
        val fr = RaysidProtocol.parseSpectrum(f)!!
        assertThat(fr.divisor).isEqualTo(1)
        assertThat(fr.startChannel).isEqualTo(100)
        assertThat(fr.truncated).isFalse()
        assertThat(fr.values.map { it.toLong() })
            .containsExactly(1000L, 1001L, 999L, 1006L, 1106L, 1006L, 2006L, 1006L, 3053L, 33053L, 53L).inOrder()
    }

    @Test
    fun spectrumDivisorsSpreadValuesOverFullChannels_handConstructed() {
        // ÷3 at start channel 687: each value fills 3 channels from X on (API.md §4.4.1).
        val fr = RaysidProtocol.parseSpectrum(RaysidProtocol.frame(RaysidProtocol.T_SPECTRUM_3, hex("AF 02 2C 01 00 41 03")))!!
        assertThat(fr.startChannel).isEqualTo(687)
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
        val fr = RaysidProtocol.parseSpectrum(RaysidProtocol.frame(RaysidProtocol.T_SPECTRUM_1, hex("00 00 0A 00 00 C5 01 00")))!!
        assertThat(fr.truncated).isTrue()
        assertThat(fr.values.toList()).containsExactly(10.0)
        assertThat(RaysidProtocol.parseSpectrum(RaysidProtocol.frame(RaysidProtocol.T_SPECTRUM_1, hex("08 07 00 00 00 00")))).isNull() // start 1800
    }

    @Test
    fun fullLengthFrameUsesLengthByteZero_handConstructed() {
        // 7 header + 3 × (control 0x7F + 63 int8) + (0x75 + 53 int8) + 3 checksum = 256 → size byte 0.
        val body = java.io.ByteArrayOutputStream()
        body.write(hex("00 00 0A 00 00"))
        repeat(3) { body.write(0x7F); repeat(63) { body.write(1) } }
        body.write(0x75); repeat(53) { body.write(1) }
        val f = RaysidProtocol.frame(RaysidProtocol.T_SPECTRUM_1, body.toByteArray())
        assertThat(f.size).isEqualTo(256)
        assertThat(f[0].toInt()).isEqualTo(0)
        val fr = RaysidProtocol.parseSpectrum(f)!!
        assertThat(fr.values.size).isEqualTo(1 + 3 * 63 + 53)
        assertThat(fr.values.last()).isWithin(1e-9).of(10.0 + 3 * 63 + 53)
        val out = RaysidFramer().feed(f + RaysidProtocol.encodeCps(1.0, 0.01))
        assertThat(out.filterIsInstance<FramerOutput.Frame>().map { it.bytes.size }).containsExactly(256, 12).inOrder()
    }

    @Test
    fun spectrumCodecRoundTrips() {
        val rnd = Random(5)
        for (div in listOf(1, 3, 9)) {
            val n = (RaysidProtocol.FULL_CHANNELS + div - 1) / div
            val sums = LongArray(n) { (if (rnd.nextInt(10) == 0) rnd.nextLong(0, 900_000) else rnd.nextLong(0, 300)) * div }
            val frames = RaysidProtocol.encodeSpectrum(sums, div)
            assertThat(frames.all { it.size <= RaysidProtocol.MAX_FRAME }).isTrue()
            val asm = RaysidProtocol.SpectrumAssembler()
            for (f in frames) {
                assertThat(RaysidProtocol.checksumOk(f)).isTrue()
                assertThat(RaysidProtocol.frameSize(f[0].toInt() and 0xFF)).isEqualTo(f.size)
                asm.apply(RaysidProtocol.parseSpectrum(f)!!)
            }
            assertThat(asm.coveredChannels).isEqualTo(RaysidProtocol.FULL_CHANNELS)
            for (ch in 0 until RaysidProtocol.FULL_CHANNELS) assertThat(asm.values[ch]).isWithin(1e-6).of(sums[ch / div] / div.toDouble())
        }
    }

    // ---- calibration -------------------------------------------------------------------------------------

    @Test
    fun calibrationAnchorsStayMonotonicForExtremeCh239() {
        for (range in EnergyRange.entries) for (f in listOf(600.0, 700.0, 847.0, 950.0, 1000.0, 1100.0)) {
            val a = RaysidCalibration.anchors(range, f)
            for (i in 1 until a.channel.size) assertThat(a.channel[i]).isGreaterThan(a.channel[i - 1])
        }
        // 609 keV never lands before 583 keV
        assertThat(RaysidCalibration.energyKeV(1500.0, EnergyRange.LOW, 1100.0)).isWithin(1e-9).of(661.7)
    }

    @Test
    fun calibrationPerRange() {
        // App axis (nullt3r anchors): Cs-137 at channel 1500 in the 1000 keV range; raysid-app found it near 1485.
        assertThat(RaysidCalibration.energyKeV(1500.0, EnergyRange.LOW)).isWithin(1e-9).of(661.7)
        assertThat(RaysidCalibration.channelOf(661.7, EnergyRange.LOW)).isWithin(15.0).of(1485.0) // 1 % in channel
        assertThat(RaysidCalibration.energyKeV(847.0, EnergyRange.LOW)).isWithin(1e-9).of(239.0)
        assertThat(RaysidCalibration.energyKeV(1800.0, EnergyRange.MID)).isWithin(1e-9).of(2100.0)
        assertThat(RaysidCalibration.energyKeV(1800.0, EnergyRange.HIGH)).isWithin(1e-9).of(3500.0)
        // The polynomial handed to polynomial-only consumers stays within 6 % of every reference
        // line from 60 keV up, for every plausible 239 keV channel, and is monotonic.
        for (range in EnergyRange.entries) for (f in listOf(800.0, 820.0, 847.0, 870.0, 900.0)) {
            val c = RaysidCalibration.polynomial(range, f)
            assertThat(c).hasSize(RaysidCalibration.degreeFor(range) + 1)
            fun e(x: Double) = c.foldIndexed(0.0) { i, acc, k -> acc + k * Math.pow(x, i.toDouble()) }
            val a = RaysidCalibration.anchors(range, f)
            for (i in a.keV.indices) {
                if (a.keV[i] < 59.0 || a.channel[i] >= 1800.0) continue
                assertThat(e(a.channel[i])).isWithin(0.06 * a.keV[i]).of(a.keV[i])
            }
            val es = (40..1799).map { e(it.toDouble()) }
            assertThat(es.zipWithNext().all { (p, q) -> q > p }).isTrue()
            // the table is the app axis itself
            assertThat(RaysidCalibration.table(range, f)[1500]).isWithin(1e-9).of(RaysidCalibration.energyKeV(1500.0, range, f))
        }
        // the 239 keV reference: average if plausible, else instant, else nominal
        val st = RaysidProtocol.StatusPacket(20.0, 50, false, 850, 3.0, 1, 0)
        assertThat(RaysidCalibration.ch239Of(st)).isEqualTo(850.0)
        assertThat(RaysidCalibration.ch239Of(st.copy(avgCh239 = 846.5))).isEqualTo(846.5)
        // LuRaCs' encoding (700 + u16, raw 147) read with nullt3r's formula gives ≈ 701: not trusted
        assertThat(RaysidCalibration.ch239Of(st.copy(ch239 = 847, avgCh239 = 147 / 100.0 + 700.0))).isEqualTo(847.0)
        assertThat(RaysidCalibration.ch239Of(st.copy(ch239 = 400, avgCh239 = 846.0))).isEqualTo(RaysidCalibration.NOMINAL_CH239)
        assertThat(RaysidCalibration.ch239Of(null)).isEqualTo(RaysidCalibration.NOMINAL_CH239)
    }

    // ---- framer ----------------------------------------------------------------------------------------

    private fun frames(): List<ByteArray> = listOf(
        capturedCps,
        RaysidProtocol.encodeStatus(21.0, 55, charging = false),
        RaysidProtocol.encodeMeta(RaysidProtocol.MetaPacket(1, 2.0, 3, 4)),
        RaysidProtocol.encodeSettings(RaysidProtocol.Settings.defaults()),
        RaysidProtocol.encodeEvent(1, 5),
    ) + RaysidProtocol.encodeSpectrum(LongArray(600) { it * 7L }, 1) + listOf(RaysidProtocol.encodeCps(13.0, 0.065))

    private fun joined(frames: List<ByteArray>, delimiter: Int?) =
        frames.fold(ByteArray(0)) { acc, f -> acc + f + (delimiter?.let { byteArrayOf(it.toByte()) } ?: ByteArray(0)) }

    private fun framesOf(out: List<FramerOutput>) = out.filterIsInstance<FramerOutput.Frame>().map { it.bytes.toHex() }

    @Test
    fun framerHandlesEveryReportedDelimiterAtEverySplit() {
        // none; API.md 0x55 and 0x10 (live device); nullt3r 0x72; Vit882 0x84 (and 0x10 after a restart)
        val fs = frames()
        for (delimiter in listOf(null, 0x55, 0x10, 0x72, 0x84, 0x00, 0x17, 0x30)) {
            val bytes = joined(fs, delimiter)
            for (chunk in listOf(1, 2, 3, 7, 20, 182, 244, 512)) {
                val framer = RaysidFramer()
                val out = bytes.toList().chunked(chunk).flatMap { framer.feed(it.toByteArray()) }
                assertThat(framesOf(out)).containsExactlyElementsIn(fs.map { it.toHex() }).inOrder()
                assertThat(out.filterIsInstance<FramerOutput.Discarded>()).isEmpty()
                if (delimiter != null) {
                    // the last delimiter waits for the next frame to decide
                    assertThat(framer.delimiterBytes).isAtLeast(fs.size - 1L)
                    assertThat(framer.lastDelimiter).isEqualTo(delimiter)
                }
            }
        }
    }

    @Test
    fun framerResynchronisesAfterGarbageAndTruncation() {
        val fs = frames()
        val framer = RaysidFramer()
        val garbage = Random(9).nextBytes(97)
        val truncatedCps = RaysidProtocol.encodeCps(99.0, 0.5).copyOf(7)
        val out = framer.feed(garbage) + framer.feed(truncatedCps) + joined(fs, 0x10).toList().chunked(20).flatMap { framer.feed(it.toByteArray()) }
        // Every real frame after the noise still comes out: a false start can delay, not eat, a checksummed frame.
        assertThat(framesOf(out)).containsAtLeastElementsIn(fs.map { it.toHex() })
        assertThat(out.filterIsInstance<FramerOutput.Discarded>()).isNotEmpty()
    }

    @Test
    fun truncatedLongFrameDoesNotHoldBackLaterFrames() {
        val fragment = RaysidProtocol.encodeSpectrum(LongArray(1800) { 50L + it % 7 }, 1).first()
        assertThat(fragment.size).isGreaterThan(200)
        val cps = (1..10).map { RaysidProtocol.encodeCps(10.0 + it, 0.05) }
        val bytes = fragment.copyOf(60) + joined(cps, null)
        assertThat(bytes.size).isLessThan(fragment.size)
        val framer = RaysidFramer()
        val out = bytes.toList().chunked(20).flatMap { framer.feed(it.toByteArray()) }
        assertThat(framesOf(out)).containsExactlyElementsIn(cps.map { it.toHex() }).inOrder()
        assertThat(out.filterIsInstance<FramerOutput.Discarded>().sumOf { it.bytes.size }).isEqualTo(60)
    }

    @Test
    fun framerPassesUnknownTypesWithAValidChecksum() {
        val unknown = RaysidProtocol.frame(0x23, hex("01 02"))
        val out = RaysidFramer().feed(unknown + capturedCps)
        assertThat(framesOf(out)).containsExactly(unknown.toHex(), capturedCps.toHex()).inOrder()
        // zeros never make a frame
        assertThat(framesOf(RaysidFramer().feed(ByteArray(300)))).isEmpty()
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
