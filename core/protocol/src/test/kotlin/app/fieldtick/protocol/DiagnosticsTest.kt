package app.fieldtick.protocol

import app.fieldtick.codec.toHex
import app.fieldtick.protocol.sim.Scenarios
import app.fieldtick.protocol.sim.SimulatedRadiacode
import com.google.common.truth.Truth.assertThat
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test

class DiagnosticsTest {

    // ---- pure parsers (reference fixtures where they exist) ---------------------------------

    @Test
    fun batchReplyFollowsHaRadiacodeFixtures() {
        // ha test_diagnostic_batch_decodes_hardware_values: RC-103 FW 4.14, VBIAS 26963, MCU temp 2971, Vref 2093.
        val p = ByteWriter().i32(0b111).i32(26963).i32(2971).i32(2093).toByteArray()
        assertThat(VsfrBatch.parse(p, 3)).containsExactly(26963L, 2971L, 2093L).inOrder()
        // ha test_diagnostic_batch_rejected_registers_are_none: only bit 0 valid, invalid values omitted.
        val q = ByteWriter().i32(0b001).i32(26963).toByteArray()
        assertThat(VsfrBatch.parse(q, 3)).containsExactly(26963L, null, null).inOrder()
        // too short for the declared valid registers
        assertThrows(ProtocolException::class.java) { VsfrBatch.parse(ByteWriter().i32(0b11).i32(1).toByteArray(), 2) }
        assertThrows(ProtocolException::class.java) { VsfrBatch.parse(ByteArray(2), 1) }
    }

    @Test
    fun batchArgsMatchCdumpLayout() {
        // cdump batch_read_vsfrs: <I count> then <I id> each.
        assertThat(VsfrBatch.buildArgs(listOf(Vsfr.VBIAS_mV, Vsfr.SYS_MCU_TEMP)).toHex())
            .isEqualTo("02000000" + "00c00000" + "0d00ffff")
        assertThrows(IllegalArgumentException::class.java) { VsfrBatch.buildArgs(List(33) { it }) }
    }

    @Test
    fun registersDecodeFromLowBytesWithScaling() {
        val vbias = VsfrCatalog.byAddress(Vsfr.VBIAS_mV)!!
        assertThat(RegisterReading(vbias, 26963).display).isEqualTo("26963 mV")
        val mcu = VsfrCatalog.byAddress(Vsfr.SYS_MCU_TEMP)!!
        assertThat(RegisterReading(mcu, 2971).value).isWithin(1e-9).of(29.71)
        assertThat(RegisterReading(mcu, (-150).toLong() and 0xFFFFFFFFL).value).isWithin(1e-9).of(-1.5)
        // ha test_signed_int16_register_format: ACC_X -512 in the low half.
        val acc = VsfrCatalog.byAddress(0x8025)!!
        assertThat(RegisterReading(acc, 0xFE00).value).isEqualTo(-512.0)
        val temp = VsfrCatalog.byAddress(Vsfr.TEMP_degC)!!
        assertThat(RegisterReading(temp, 21.5f.toRawBits().toLong()).display).isEqualTo("21.50 °C")
        val sound = VsfrCatalog.byAddress(Vsfr.SOUND_ON)!!
        assertThat(RegisterReading(sound, 1).display).isEqualTo("true")
        assertThat(RegisterReading(sound, null).display).isEqualTo("—")
        assertThat(RegisterReading(sound, 1).rawHex).isEqualTo("0x00000001")
    }

    @Test
    fun sfrFileParserAcceptsHaFixtureAndToleratesNoise() {
        // ha test_decode_sfr_file_plain_ascii (+ trailing NULs) and the truncated-byte variant.
        val d = SfrFileParser.parse("0x0500 1 int unsigned DEVICE_CTRL\n0x8024 4 float TEMP_degC\u0000\u0000".toByteArray())
        assertThat(d.entries.map { it.name }).containsExactly("DEVICE_CTRL", "TEMP_degC").inOrder()
        assertThat(d.entries[0].sizeBytes).isEqualTo(1)
        assertThat(d.entries[0].signed).isFalse()
        assertThat(d.entries[1].type).isEqualTo(SfrType.FLOAT)
        assertThat(d.entries[1].unit).isEqualTo("°C") // enriched from the catalogue
        val t = SfrFileParser.parse(byteArrayOf(*"0x0500 1 int unsigned DEVICE".toByteArray(), 0xFF.toByte()))
        assertThat(t.entries.single().address).isEqualTo(0x0500)
        // other separators/orders, comments, unparseable lines kept, no exception
        val o = SfrFileParser.parse("; header\nDISP_BRT=0x0511,1,uint\nSYS_MCU_TEMP | 0xFFFF000D | 4 | int | signed\nhello world\n")
        assertThat(o.entries.map { it.addressHex }).containsExactly("0x0511", "0xFFFF000D").inOrder()
        assertThat(o.entries[1].scale).isEqualTo(0.01)
        assertThat(o.unparsedLines).containsExactly("hello world")
        assertThat(SfrFileParser.parse(ByteArray(0)).entries).isEmpty()
        assertThat(SfrFileParser.parse(byteArrayOf(0, 0)).entries).isEmpty()
    }

    @Test
    fun sfrParserNeverThrowsOnRandomBytes() {
        val rnd = Random(7)
        repeat(300) { SfrFileParser.parse(rnd.nextBytes(rnd.nextInt(0, 400))) }
    }

    @Test
    fun catalogueMarksActionRegisters() {
        assertThat(VsfrCatalog.actionAddresses).containsAtLeast(Vsfr.PLAY_SIGNAL, Vsfr.DOSE_RESET, Vsfr.DEVICE_ON, 0x0603, 0xC002)
        assertThat(VsfrCatalog.entries.map { it.address }.toSet()).hasSize(VsfrCatalog.entries.size)
    }

    @Test
    fun signatureSerialStatusParse() {
        val sig = ByteWriter().i32(0x1234ABCD).u8(7).bytes("rc.bin\u0000".toByteArray()).u8(3).bytes("abc".toByteArray()).toByteArray()
        assertThat(FirmwareSignature.parse(sig)).isEqualTo(FirmwareSignature(0x1234ABCD, "rc.bin", "abc"))
        assertThat(FirmwareSignature.parse(sig).signatureHex).isEqualTo("1234ABCD")
        assertThrows(TruncatedException::class.java) { FirmwareSignature.parse(sig.copyOf(8)) }

        val hs = ByteWriter().i32(8).i32(0x00350041).i32(0x31335009).toByteArray()
        assertThat(HardwareSerial.parse(hs).display).isEqualTo("00350041-31335009")
        assertThrows(ProtocolException::class.java) { HardwareSerial.parse(ByteWriter().i32(6).i32(0).toByteArray()) }
        assertThrows(ProtocolException::class.java) { HardwareSerial.parse(ByteWriter().i32(4).i32(0).u8(1).toByteArray()) }

        assertThat(DeviceStatus.parse(ByteWriter().i32(0x41).toByteArray()).hex).isEqualTo("0x00000041")
        assertThrows(ProtocolException::class.java) { DeviceStatus.parse(ByteArray(5)) }
    }

    @Test
    fun getVersionCarriesBootAndApplicationBuilds() {
        // Two-tuple layout (cdump fw_version); build strings as in ha's 4.15 profile table.
        val p = ByteWriter().u16(1).u16(4).u8(20).bytes("Jan 10 2024 12:00:00".toByteArray())
            .u16(15).u16(4).u8(21).bytes("Oct 15 2026 10:18:57\u0000".toByteArray()).toByteArray()
        val v = FirmwareVersion.parse(p)
        assertThat(v.bootDisplay).isEqualTo("4.1")
        assertThat(v.bootBuild).isEqualTo("Jan 10 2024 12:00:00")
        assertThat(v.display).isEqualTo("4.15")
        assertThat(v.build).isEqualTo("Oct 15 2026 10:18:57")
    }

    @Test
    fun borlandRandMatchesTheCLibrarySequence() {
        // LCG state 1 → outputs computed independently: (s·0x015A4E35 + 1) mod 2³², bits 16..30.
        var s = 1
        val outs = List(5) { s = BorlandRand.next(s); BorlandRand.output(s) }
        assertThat(outs).containsExactly(346, 130, 10982, 1090, 11656).inOrder()
    }

    @Test
    fun flashPublicAreaRoundTripsAndRejectsBadReplies() {
        val a = SimulatedRadiacode.FLASH_AREA
        val enc = FlashPublicArea.encode(a, seed = 0x13572468)
        // masked: the product name must not be visible in the raw reply
        assertThat(RawBlob(enc).printableRuns().none { it.contains("RadiaCode") }).isTrue()
        val d = FlashPublicArea.parse(enc)
        assertThat(d.copy(decryptedSize = 0)).isEqualTo(a)
        assertThat(d.decryptedSize).isEqualTo(448)
        // device error status (InvalidAreaName = 12)
        val err = assertThrows(DeviceRejectedException::class.java) { FlashPublicArea.parse(ByteWriter().i32(12).toByteArray()) }
        assertThat(err.message).contains("InvalidAreaName")
        // truncated / garbage replies never decode silently
        assertThrows(ProtocolException::class.java) { FlashPublicArea.parse(enc.copyOf(100)) }
        val rnd = Random(9)
        repeat(200) { runCatching { FlashPublicArea.parse(ByteWriter().i32(0).bytes(rnd.nextBytes(rnd.nextInt(0, 300))).toByteArray()) }
            .onFailure { assertThat(it).isInstanceOf(ProtocolException::class.java) } }
    }

    @Test
    fun rawBlobExtractsPrintableRuns() {
        val b = RawBlob(byteArrayOf(1, 0, *"HELLO".toByteArray(), 0, *"ab".toByteArray(), -1, *"WORLD!".toByteArray()))
        assertThat(b.printableRuns()).containsExactly("HELLO", "WORLD!").inOrder()
        assertThat(b.size).isEqualTo(17)
    }

    // ---- against the simulator -------------------------------------------------------------

    private var now = 1_000_000L
    private fun sim() = SimulatedRadiacode(Scenarios.constant(30.0), { now }, Random(1))

    @Test
    fun simulatorServesAllVerboseReads() = runTest {
        val s = sim().apply { textMessage = "Hi" }
        val c = RadiacodeClient(s)
        c.handshake()
        assertThat(c.readFirmwareVersion().bootBuild).isEqualTo(SimulatedRadiacode.BOOT)
        assertThat(c.readHardwareSerial().display).isEqualTo(SimulatedRadiacode.HW_SERIAL)
        assertThat(c.readStatus().flags).isEqualTo(0)
        assertThat(c.readFirmwareSignature().idString).isEqualTo(SimulatedRadiacode.SIG_ID)
        assertThat(c.readTextMessage()).isEqualTo("Hi")
        assertThat(c.readConfigurationText()).contains("SpecFormatVersion")
        val dir = c.readSfrDirectory()
        assertThat(dir.entries.size).isEqualTo(VsfrCatalog.entries.size)
        assertThat(dir.unparsedLines).isEmpty()
        val regs = c.readRegisters(VsfrCatalog.merged(dir))
        assertThat(regs.none { it.info.action }).isTrue()
        assertThat(regs.first { it.info.name == "VBIAS_mV" }.display).isEqualTo("26963 mV")
        assertThat(regs.first { it.info.name == "ACC_X" }.valid).isFalse()
        assertThat(regs.size).isGreaterThan(VsfrBatch.MAX_PER_REQUEST) // exercised chunking
        val h = c.readHealthRegisters()
        assertThat(h.mcuTemperatureC).isWithin(1e-9).of(29.71)
        assertThat(h.sipmBiasMv).isEqualTo(26963)
        assertThat(h.detectorTemperatureC).isWithin(1e-6).of(21.5)
        assertThat(c.readHardwareConfigRaw().printableRuns()).contains("SIM-HW-A")
        assertThat(c.readFirmwareImageInfoRaw().size).isEqualTo(16)
        assertThat(c.readBluetoothFirmwareRaw()).isEqualTo(0x00010203L)
        val flash = c.readFlashPublicArea()
        assertThat(flash.signatureValid).isTrue()
        assertThat(flash.productName).isEqualTo("RadiaCode RC-110 (simulated)")
        assertThat(flash.targetFileName).isEqualTo("rc-110.bin")
        assertThat(ExperimentalReads.firmwareDescriptor(c).printableRuns().single()).startsWith("SIMULATED")
        // live link still fine afterwards
        now += 2_000
        assertThat(c.readDataBuf().complete).isTrue()
    }

    @Test
    fun actionRegistersAreNeverBatchRead() = runTest {
        val c = RadiacodeClient(sim())
        c.handshake()
        assertThat(failure { c.readVsfrBatch(listOf(Vsfr.PLAY_SIGNAL)) }).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun missingSfrFileIsARejectedRead() = runTest {
        val s = sim().apply { serveSfrFile = false }
        val c = RadiacodeClient(s)
        c.handshake()
        assertThat(failure { c.readSfrDirectory() }).isInstanceOf(DeviceRejectedException::class.java)
    }

    private suspend fun failure(block: suspend () -> Unit): Throwable? = try { block(); null } catch (e: Throwable) { e }
}
