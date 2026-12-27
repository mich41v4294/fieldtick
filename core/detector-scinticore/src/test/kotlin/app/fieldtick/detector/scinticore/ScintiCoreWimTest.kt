package app.fieldtick.detector.scinticore

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.CharacteristicRole
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.MatchConfidence
import app.fieldtick.detector.NordicUart
import app.fieldtick.detector.WriteType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** WIM GATT layout, payload codecs, chunk math and advertisement matching — all pure. */
class ScintiCoreWimTest {

    @Test
    fun profileUsesTheRealVendorUuidsAndRoles() {
        val p = ScintiCoreWim.profile()
        assertThat(p.validate()).isEmpty()
        assertThat(p.name).isEqualTo("ScintiCore WIM")
        assertThat(p.serviceUuid.toString()).isEqualTo("555a0001-0000-467a-9538-01f0652c74e8")
        assertThat(p.preferredMtu).isEqualTo(512)
        fun spec(uuid: java.util.UUID) = p.spec(uuid)!!
        assertThat(spec(ScintiCoreWim.TELEMETRY).roles).containsExactly(CharacteristicRole.INBOUND)
        assertThat(spec(ScintiCoreWim.SPEC_DATA).roles).containsExactly(CharacteristicRole.INBOUND)
        assertThat(spec(ScintiCoreWim.CLICK_STREAM).roles).containsExactly(CharacteristicRole.INBOUND)
        assertThat(spec(ScintiCoreWim.HW_STATS).roles).containsExactly(CharacteristicRole.READ)
        assertThat(spec(ScintiCoreWim.DET_CONFIG).roles).containsExactly(CharacteristicRole.READ, CharacteristicRole.WRITE)
        assertThat(spec(ScintiCoreWim.DET_CONFIG).writeType).isEqualTo(WriteType.WITH_RESPONSE)
        assertThat(spec(ScintiCoreWim.UI_CONFIG).writeType).isEqualTo(WriteType.WITH_RESPONSE)
        assertThat(spec(ScintiCoreWim.CMD).roles).containsExactly(CharacteristicRole.WRITE)
        assertThat(spec(ScintiCoreWim.SPEC_REQ).roles).containsExactly(CharacteristicRole.WRITE)
        assertThat(spec(ScintiCoreWim.POWER).roles).containsExactly(CharacteristicRole.WRITE)
        // characteristic UUIDs follow the documented 555a0002..000a pattern
        for ((uuid, low) in listOf(
            ScintiCoreWim.TELEMETRY to 0x0002, ScintiCoreWim.HW_STATS to 0x0003, ScintiCoreWim.DET_CONFIG to 0x0004,
            ScintiCoreWim.UI_CONFIG to 0x0005, ScintiCoreWim.CMD to 0x0006, ScintiCoreWim.SPEC_REQ to 0x0007,
            ScintiCoreWim.SPEC_DATA to 0x0008, ScintiCoreWim.POWER to 0x0009, ScintiCoreWim.CLICK_STREAM to 0x000a,
        )) {
            assertThat(uuid.toString()).endsWith("%04x-0000-467a-9538-01f0652c74e8".format(low))
        }
    }

    @Test
    fun telemetryRoundTripsAndRejectsMalformed() {
        val t = ScintiCoreWim.Telemetry(cps = 1234, doseMicroSvH = 0.42, batteryPct = 83)
        val bytes = ScintiCoreWim.encodeTelemetry(t)
        assertThat(bytes.size).isEqualTo(7)
        val back = ScintiCoreWim.decodeTelemetry(bytes)!!
        assertThat(back.cps).isEqualTo(1234)
        assertThat(back.doseMicroSvH).isWithin(1e-7).of(0.42) // f32 round trip
        assertThat(back.batteryPct).isEqualTo(83)
        // little-endian check: cps low byte first
        assertThat(bytes[0]).isEqualTo((1234 and 0xFF).toByte())
        assertThat(bytes[1]).isEqualTo(((1234 ushr 8) and 0xFF).toByte())
        assertThat(ScintiCoreWim.decodeTelemetry(bytes.copyOf(6))).isNull() // too short
        assertThat(ScintiCoreWim.decodeTelemetry(ScintiCoreWim.encodeTelemetry(t.copy(batteryPct = 101)))).isNull()
        // A NaN/negative dose (e.g. blank dose coefficient) drops only the dose: cps and battery are still good.
        for (bad in listOf(Double.NaN, -0.5, Double.POSITIVE_INFINITY)) {
            val partial = ScintiCoreWim.decodeTelemetry(ScintiCoreWim.encodeTelemetry(t.copy(doseMicroSvH = bad)))!!
            assertThat(partial.doseMicroSvH).isNull()
            assertThat(partial.cps).isEqualTo(1234)
            assertThat(partial.batteryPct).isEqualTo(83)
        }
    }

    @Test
    fun payloadLayoutsMatchTheFirmwareMemcpyOrder() {
        // wim/ble_task.c:334-336 — memcpy(&telem_buf[0], &CPS, 2); [2] float; [6] battery (ESP32-C6 is little-endian)
        val telem = ScintiCoreWim.decodeTelemetry(
            byteArrayOf(0xD2.toByte(), 0x04, 0x3D, 0x0A, 0xD7.toByte(), 0x3E, 0x53) // 1234 cps, 0.42f, 83 %
        )!!
        assertThat(telem.cps).isEqualTo(1234)
        assertThat(telem.doseMicroSvH).isWithin(1e-7).of(0.42)
        assertThat(telem.batteryPct).isEqualTo(83)
        // ble_task.c:139-143 — buzzer, vibrator, float en_mult @2, int32 en_offset @6, u16 divider @10
        val cfg = ScintiCoreWim.decodeDetectorConfig(
            byteArrayOf(
                0, 1, 0xB6.toByte(), 0xF3.toByte(), 0x9D.toByte(), 0x3F, // 1.234f
                0xE2.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), // -30
                0x0A, 0x00,
            )
        )!!
        assertThat(cfg.vibratorEnabled).isTrue()
        assertThat(cfg.energyMultKeVPerChannel).isWithin(1e-6).of(1.234)
        assertThat(cfg.energyOffsetKeV).isEqualTo(-30)
        assertThat(cfg.indicatorDivider).isEqualTo(10)
        // ble_task.c:63-68 — beep, click, log, sleep, ble_clicks
        val ui = ScintiCoreWim.decodeUiConfig(byteArrayOf(1, 0, 1, 0, 1))!!
        assertThat(ui).isEqualTo(ScintiCoreWim.UiConfig(true, false, true, false, true))
        // ble_task.c:184-185 — spectrum request is start u16 LE, len u16 LE; 4096 = 00 10
        assertThat(ScintiCoreWim.encodeSpectrumRequest(0, 4096)).isEqualTo(byteArrayOf(0, 0, 0, 0x10))
        // ble_task.c:313-318 — chunk: start u16, size u16, u32[] counts
        val chunk = ScintiCoreWim.decodeSpectrumChunk(
            byteArrayOf(0x80.toByte(), 0, 2, 0, 5, 0, 0, 0, 0x00, 0x01, 0, 0)
        )!!
        assertThat(chunk.startChannel).isEqualTo(128)
        assertThat(chunk.counts.toList()).containsExactly(5L, 256L).inOrder()
    }

    @Test
    fun wimFailureSentinelsAreRecognisedAsUnknownNotAsCalibration() {
        // detector.c:565 returns -1.0f from DetectorReadEnergyMultiplier, :613 and :766 return 0xFFFF
        val sentinel = ScintiCoreWim.decodeDetectorConfig(
            byteArrayOf(0, 0, 0, 0, 0x80.toByte(), 0xBF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0, 0, 0xFF.toByte(), 0xFF.toByte())
        )!!
        assertThat(sentinel.energyMultKeVPerChannel).isEqualTo(-1.0)
        assertThat(sentinel.calibrationKnown).isFalse()
        assertThat(sentinel.dividerKnown).isFalse()
        val real = ScintiCoreWim.DetectorConfig(false, false, 0.7, 12, 10)
        assertThat(real.calibrationKnown).isTrue()
        assertThat(real.dividerKnown).isTrue()
        assertThat(real.copy(energyOffsetKeV = ScintiCoreWim.UNKNOWN_U16).calibrationKnown).isFalse()
        assertThat(real.copy(energyMultKeVPerChannel = 0.0).calibrationKnown).isFalse()
    }

    @Test
    fun wireSlopeSurvivesTheWimAndDpuFloatTruncation() {
        // The WIM sends (uint32_t)(f * 1000.f) as $SEM; the DPU reads it back through /1000.f then *1000.f.
        fun viaWimAndDpu(kev: Double): Long {
            val f = ScintiCoreWim.multiplierForWire(kev).toFloat()
            return ScintiCoreProtocol.multiplierReadback((f * 1000f).toLong())
        }
        // every slope the DPU can hold (all but ~2 % of milli values) is stored exactly, 0.001 .. 8.000 keV/ch
        var misses = 0
        for (m in 1..8000L) if (viaWimAndDpu(m / 1000.0) != m) misses++
        assertThat(misses).isLessThan(8000 / 40)
    }

    @Test
    fun hardwareStatsRoundTrip() {
        val s = ScintiCoreWim.HardwareStats(temperatureC = 22.4, biasVolts = 0.0)
        assertThat(ScintiCoreWim.decodeHardwareStats(ScintiCoreWim.encodeHardwareStats(s))!!.temperatureC).isWithin(1e-6).of(22.4)
        assertThat(ScintiCoreWim.decodeHardwareStats(ScintiCoreWim.encodeHardwareStats(s))!!.biasVolts).isEqualTo(0.0)
        // all-zero bytes decode as the WIM firmware's current 0.0 °C / 0.0 V report
        val zeros = ScintiCoreWim.decodeHardwareStats(ByteArray(8))
        assertThat(zeros!!.temperatureC).isEqualTo(0.0)
        assertThat(zeros.biasVolts).isEqualTo(0.0)
        assertThat(ScintiCoreWim.decodeHardwareStats(ByteArray(7))).isNull()
        // temperature outside the sane range
        val badTemp = ScintiCoreWim.encodeHardwareStats(ScintiCoreWim.HardwareStats(500.0, 0.0))
        assertThat(ScintiCoreWim.decodeHardwareStats(badTemp)).isNull()
        // the TMP102 ceiling: 125 °C is legitimate, beyond it is corruption
        assertThat(ScintiCoreWim.decodeHardwareStats(ScintiCoreWim.encodeHardwareStats(ScintiCoreWim.HardwareStats(125.0, 0.0)))!!.temperatureC).isEqualTo(125.0)
        assertThat(ScintiCoreWim.decodeHardwareStats(ScintiCoreWim.encodeHardwareStats(ScintiCoreWim.HardwareStats(125.1, 0.0)))).isNull()
        assertThat(ScintiCoreWim.decodeHardwareStats(ScintiCoreWim.encodeHardwareStats(ScintiCoreWim.HardwareStats(-60.1, 0.0)))).isNull()
    }

    @Test
    fun detectorConfigRoundTripsAndRejectsMalformed() {
        val c = ScintiCoreWim.DetectorConfig(
            buzzerEnabled = false, vibratorEnabled = true,
            energyMultKeVPerChannel = 1.234, energyOffsetKeV = -30, indicatorDivider = 10,
        )
        val back = ScintiCoreWim.decodeDetectorConfig(ScintiCoreWim.encodeDetectorConfig(c))
        assertThat(back!!.energyMultKeVPerChannel).isWithin(1e-6).of(1.234)
        assertThat(back.energyOffsetKeV).isEqualTo(-30)
        assertThat(back.indicatorDivider).isEqualTo(10)
        assertThat(back.vibratorEnabled).isTrue()
        assertThat(ScintiCoreWim.decodeDetectorConfig(ByteArray(11))).isNull()
        // NaN multiplier
        val nan = ScintiCoreWim.encodeDetectorConfig(c).also {
            java.nio.ByteBuffer.wrap(it, 2, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(Float.NaN)
        }
        assertThat(ScintiCoreWim.decodeDetectorConfig(nan)).isNull()
        assertThat(ScintiCoreWim.decodeDetectorConfig(ScintiCoreWim.encodeDetectorConfig(c).also {
            java.nio.ByteBuffer.wrap(it, 2, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(Float.POSITIVE_INFINITY)
        })).isNull()
    }

    @Test
    fun uiConfigRoundTrips() {
        val u = ScintiCoreWim.UiConfig(true, false, true, false, true)
        val back = ScintiCoreWim.decodeUiConfig(ScintiCoreWim.encodeUiConfig(u))
        assertThat(back).isEqualTo(u)
        assertThat(ScintiCoreWim.decodeUiConfig(ByteArray(4))).isNull()
    }

    @Test
    fun spectrumChunksRoundTripAndAreBoundsChecked() {
        val counts = LongArray(125) { it.toLong() }
        val chunk = ScintiCoreWim.decodeSpectrumChunk(ScintiCoreWim.encodeSpectrumChunk(1000, counts))
        assertThat(chunk!!.startChannel).isEqualTo(1000)
        assertThat(chunk.counts).isEqualTo(counts)
        // full spectrum: 33 chunks of 125 cover 4096 (last one 121)
        var sent = 0
        var covered = 0
        while (sent < 4096) {
            val n = minOf(ScintiCoreWim.maxChannelsForMtu(512), 4096 - sent)
            val enc = ScintiCoreWim.encodeSpectrumChunk(sent, LongArray(n) { (sent + it).toLong() })
            assertThat(enc.size).isEqualTo(4 + n * 4)
            assertThat(enc.size).isAtMost(512 - 3) // fits the MTU-3 notification limit
            val dec = ScintiCoreWim.decodeSpectrumChunk(enc)!!
            assertThat(dec.startChannel).isEqualTo(sent)
            covered += n
            sent += n
        }
        assertThat(covered).isEqualTo(4096)
        // malformed
        assertThat(ScintiCoreWim.decodeSpectrumChunk(ByteArray(3))).isNull()
        assertThat(ScintiCoreWim.decodeSpectrumChunk(ScintiCoreWim.encodeSpectrumChunk(0, longArrayOf(1, 2)).copyOf(10))).isNull() // size mismatch
        val oob = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(4090.toShort()).putShort(10.toShort()).array()
        assertThat(ScintiCoreWim.decodeSpectrumChunk(oob)).isNull() // start + n > 4096
        assertThat(runCatching { ScintiCoreWim.encodeSpectrumRequest(0, 4097) }.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun spectrumRequestEncodingMatchesTheDocumentedExample() {
        assertThat(ScintiCoreWim.encodeSpectrumRequest(0, 4096)).isEqualTo(byteArrayOf(0x00, 0x00, 0x00, 0x10))
    }

    @Test
    fun chunkSizingFollowsTheFirmwareFormula() {
        assertThat(ScintiCoreWim.maxChannelsForMtu(512)).isEqualTo(125)
        assertThat(ScintiCoreWim.maxChannelsForMtu(185)).isEqualTo(44)
        assertThat(ScintiCoreWim.maxChannelsForMtu(100)).isEqualTo(23)
        assertThat(ScintiCoreWim.maxChannelsForMtu(23)).isEqualTo(4)
        assertThat(ScintiCoreWim.maxChannelsForMtu(11)).isEqualTo(1)
        assertThat(ScintiCoreWim.maxChannelsForMtu(3)).isEqualTo(1) // failsafe
    }

    @Test
    fun matcherClaimsScintiCoreAndStrangersNot() {
        val m = ScintiCoreWim.matcher
        assertThat(m.match(Advertisement("C1", "ScintiCore", listOf(ScintiCoreWim.SERVICE))))
            .isEqualTo(MatchConfidence.NAME_AND_SERVICE)
        // the real firmware advertises only the name
        assertThat(m.match(Advertisement("C1", "ScintiCore"))).isEqualTo(MatchConfidence.NAME)
        assertThat(m.match(Advertisement("C1", null, listOf(ScintiCoreWim.SERVICE)))).isEqualTo(MatchConfidence.SERVICE_UUID)
        assertThat(m.match(Advertisement("C1", "Mi Smart Band 8"))).isEqualTo(MatchConfidence.NONE)
        assertThat(m.match(Advertisement("C1", null))).isEqualTo(MatchConfidence.NONE)
        assertThat(m.match(Advertisement("C1", "ESP32-UART", listOf(NordicUart.SERVICE)))).isEqualTo(MatchConfidence.NONE)
        assertThat(m).isInstanceOf(AdvertisementMatcher::class.java)
    }

    @Test
    fun driverDeclaresBothLinks() {
        val links = ScintiCoreDriver().links
        assertThat(links).hasSize(2)
        assertThat(links[0]).isInstanceOf(LinkProfile.BleGatt::class.java)
        assertThat((links[0] as LinkProfile.BleGatt).gatt.serviceUuid).isEqualTo(ScintiCoreWim.SERVICE)
        assertThat(links[1]).isInstanceOf(LinkProfile.UsbSerial::class.java)
        assertThat((links[1] as LinkProfile.UsbSerial).baud).isEqualTo(115_200)
        // the DPU's own USB-C (ASCII CLI) must never be offered as a binary-protocol endpoint
        assertThat((links[1] as LinkProfile.UsbSerial).ids.any { it.vid == 0x2E8A }).isFalse()
    }
}