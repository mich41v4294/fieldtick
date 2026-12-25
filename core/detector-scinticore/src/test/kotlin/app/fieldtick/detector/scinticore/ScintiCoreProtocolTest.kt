package app.fieldtick.detector.scinticore

import app.fieldtick.detector.framing.FramerOutput
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** Pure DPU protocol + framer tests: framing, little-endian layouts, checksum caveats, malformed input. */
class ScintiCoreProtocolTest {

    @Test
    fun requestFramesAre16BytesWithHeaderPaddingChecksumAndTerminator() {
        val f = ScintiCoreProtocol.encodeRequest(ScintiCoreProtocol.CMD_RCS)
        assertThat(f.size).isEqualTo(16)
        assertThat(f[0]).isEqualTo(ScintiCoreProtocol.SYNC)
        assertThat(String(f, 1, 3, Charsets.US_ASCII)).isEqualTo("RCS")
        for (i in 4..13) assertThat(f[i]).isEqualTo(ScintiCoreProtocol.PAD)
        assertThat(f[14].toInt() and 0xFF).isEqualTo(ScintiCoreProtocol.checksum(f, 0, 14))
        assertThat(f[15]).isEqualTo(ScintiCoreProtocol.TERMINATOR)

        val withPayload = ScintiCoreProtocol.encodeRequest(ScintiCoreProtocol.CMD_RHB, byteArrayOf(7))
        assertThat(withPayload[4]).isEqualTo(7.toByte())
        assertThat(ScintiCoreProtocol.checksumValid(withPayload)).isTrue()
    }

    @Test
    fun requestRejectsBadCommandsAndOversizedPayloads() {
        assertThat(runCatching { ScintiCoreProtocol.encodeRequest("rcs") }.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(runCatching { ScintiCoreProtocol.encodeRequest("RCS!", byteArrayOf(1)) }.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(runCatching { ScintiCoreProtocol.encodeRequest(ScintiCoreProtocol.CMD_RCS, ByteArray(11)) }.exceptionOrNull())
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun headerAndChecksumHelpers() {
        val rus = ScintiCoreProtocol.encodeRequest(ScintiCoreProtocol.CMD_RUS)
        assertThat(ScintiCoreProtocol.headerOf(rus)).isEqualTo("RUS")
        assertThat(ScintiCoreProtocol.checksumValid(rus)).isTrue()
        val broken = rus.copyOf().also { it[14] = (it[14] + 1).toByte() }
        assertThat(ScintiCoreProtocol.checksumValid(broken)).isFalse()
        assertThat(ScintiCoreProtocol.headerOf(broken.copyOf().also { it[15] = 'x'.code.toByte() })).isNull()
        assertThat(ScintiCoreProtocol.headerOf(ByteArray(16))).isNull()
        assertThat(ScintiCoreProtocol.headerOf(rus.copyOf(15))).isNull() // truncated
        assertThat(ScintiCoreProtocol.isBulkCommand("RHB")).isTrue()
        assertThat(ScintiCoreProtocol.isBulkCommand("RCS")).isFalse()
    }

    private fun frame(cmd: String, payload: ByteArray = ByteArray(0), size: Int = 16): ByteArray {
        val f = ByteArray(size) { ScintiCoreProtocol.PAD }
        f[0] = ScintiCoreProtocol.SYNC
        cmd.forEachIndexed { i, c -> f[1 + i] = c.code.toByte() }
        payload.forEachIndexed { i, b -> f[4 + i] = b }
        f[size - 2] = ScintiCoreProtocol.checksum(f, 0, size - 2).toByte()
        f[size - 1] = ScintiCoreProtocol.TERMINATOR
        return f
    }

    private fun u16(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte())
    private fun u32(v: Long) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())

    private fun f32(v: Float) = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(v).array()

    @Test
    fun parsesEveryDocumentedResponse() {
        assertThat(ScintiCoreProtocol.parseResponse(frame("RUS"))).isEqualTo(ScintiCoreProtocol.Echo("RUS"))
        assertThat(ScintiCoreProtocol.parseResponse(frame("SCH"))).isEqualTo(ScintiCoreProtocol.Echo("SCH"))
        assertThat(ScintiCoreProtocol.parseResponse(frame("SRH"))).isEqualTo(ScintiCoreProtocol.Echo("SRH"))
        assertThat(ScintiCoreProtocol.parseResponse(frame("RCS", u16(1234)))).isEqualTo(ScintiCoreProtocol.CountsPerSecond(1234))
        // 0x7FFFFFFF + 22.4 °C
        val raw = (ScintiCoreProtocol.TEMP_RAW_OFFSET + 22_400)
        val t = ScintiCoreProtocol.parseResponse(frame("RDT", u32(raw))) as ScintiCoreProtocol.Temperature
        assertThat(t.celsius).isWithin(1e-9).of(22.4)
        // negative temperature: 0x7FFFFFFF − 5.5 °C
        val tn = ScintiCoreProtocol.parseResponse(frame("RDT", u32(ScintiCoreProtocol.TEMP_RAW_OFFSET - 5_500))) as ScintiCoreProtocol.Temperature
        assertThat(tn.celsius).isWithin(1e-9).of(-5.5)
        val bias = ScintiCoreProtocol.parseResponse(frame("RBV", u32(30_500_000))) as ScintiCoreProtocol.BiasMicrovolts
        assertThat(bias.microvolts).isEqualTo(30_500_000L)
        assertThat(bias.volts).isWithin(1e-9).of(30.5)
        assertThat(ScintiCoreProtocol.parseResponse(frame("RIL", u16(4095)))).isEqualTo(ScintiCoreProtocol.InterruptLevel(4095))
        assertThat(ScintiCoreProtocol.parseResponse(frame("RDE", u32(12_345)))).isEqualTo(ScintiCoreProtocol.EnergyRate(12_345))
        assertThat(ScintiCoreProtocol.parseResponse(frame("RDG", f32(0.25f)))).isEqualTo(ScintiCoreProtocol.AbsorbedDoseRate(0.25))
        assertThat(ScintiCoreProtocol.parseResponse(frame("RDS", f32(0.125f)))).isEqualTo(ScintiCoreProtocol.EquivalentDoseRate(0.125))
        val head = ScintiCoreProtocol.parseResponse(frame("RST", byteArrayOf(3))) as ScintiCoreProtocol.DetectorHead
        assertThat(head.name).isEqualTo("AFBR + CsI")
        assertThat(ScintiCoreProtocol.headName(4)).isEqualTo("MicroFC + CsI")
        assertThat(ScintiCoreProtocol.parseResponse(frame("RHG", u32(999)))).isEqualTo(ScintiCoreProtocol.HistogramChannel(999))
        assertThat(ScintiCoreProtocol.parseResponse(frame("RPS", byteArrayOf(1, 0)))).isEqualTo(ScintiCoreProtocol.PeripheralState(true, false))
        assertThat(ScintiCoreProtocol.parseResponse(frame("RCE", byteArrayOf(1)))).isEqualTo(ScintiCoreProtocol.ClickOutput(true))
        assertThat(ScintiCoreProtocol.parseResponse(frame("REO", u16(30)))).isEqualTo(ScintiCoreProtocol.EnergyOffset(30))
        val mult = ScintiCoreProtocol.parseResponse(frame("REM", u32(1234))) as ScintiCoreProtocol.EnergyMultiplier
        assertThat(mult.milliPerChannel).isEqualTo(1234L)
        assertThat(mult.kevPerChannel).isWithin(1e-9).of(1.234)
        assertThat(ScintiCoreProtocol.parseResponse(frame("RID", u16(10)))).isEqualTo(ScintiCoreProtocol.IndicatorDivider(10))
        assertThat(ScintiCoreProtocol.parseResponse(frame("SEO", byteArrayOf(1)))).isEqualTo(ScintiCoreProtocol.Ack(true, "SEO"))
        assertThat(ScintiCoreProtocol.parseResponse(frame("SEM", byteArrayOf(0)))).isEqualTo(ScintiCoreProtocol.Ack(false, "SEM"))
        assertThat(ScintiCoreProtocol.parseResponse(frame("SID", byteArrayOf(1)))).isEqualTo(ScintiCoreProtocol.Ack(true, "SID"))
        assertThat(ScintiCoreProtocol.parseResponse(frame("SPS", byteArrayOf(1)))).isEqualTo(ScintiCoreProtocol.Ack(true, "SPS"))
        assertThat(ScintiCoreProtocol.parseResponse(frame("SCE", byteArrayOf(1)))).isEqualTo(ScintiCoreProtocol.Ack(true, "SCE"))
        assertThat(ScintiCoreProtocol.parseResponse(frame("SED", byteArrayOf(1)))).isEqualTo(ScintiCoreProtocol.Ack(true, "SED"))
        assertThat(ScintiCoreProtocol.parseResponse(frame("SBR", byteArrayOf(1, 2)))).isEqualTo(ScintiCoreProtocol.BaudAck(true, 2))
        assertThat(ScintiCoreProtocol.parseResponse(frame("ERR", byteArrayOf(0xFF.toByte())))).isEqualTo(ScintiCoreProtocol.Err)
        val unknown = ScintiCoreProtocol.parseResponse(frame("ZZZ", byteArrayOf(9)))
        assertThat(unknown).isInstanceOf(ScintiCoreProtocol.Unknown::class.java)
        assertThat((unknown as ScintiCoreProtocol.Unknown).command).isEqualTo("ZZZ")
    }

    @Test
    fun parsesHistogramBlocks() {
        val payload = ByteArray(512)
        for (i in 0 until 128) {
            val v = (i * 7919L) and 0xFFFFFFFFL
            payload[i * 4] = v.toByte(); payload[i * 4 + 1] = (v ushr 8).toByte()
            payload[i * 4 + 2] = (v ushr 16).toByte(); payload[i * 4 + 3] = (v ushr 24).toByte()
        }
        val f = frame("RHB", payload, size = 518)
        val b = ScintiCoreProtocol.parseResponse(f) as ScintiCoreProtocol.HistogramBlock
        assertThat(b.counts.size).isEqualTo(128)
        assertThat(b.counts[0]).isEqualTo(0L)
        assertThat(b.counts[1]).isEqualTo(7919L)
        assertThat(ScintiCoreProtocol.checksumValid(f)).isTrue()
    }

    @Test
    fun rejectsMalformedPayloads() {
        // Temperature outside the sane range (raw wraps around 0x7FFFFFFF + 200 °C).
        assertThat(ScintiCoreProtocol.parseResponse(frame("RDT", u32(ScintiCoreProtocol.TEMP_RAW_OFFSET + 200_000)))).isNull()
        // Bias above the 45.34 V converter ceiling + margin.
        assertThat(ScintiCoreProtocol.parseResponse(frame("RBV", u32(70_000_000)))).isNull()
        // 12-bit ADC above 4095.
        assertThat(ScintiCoreProtocol.parseResponse(frame("RIL", u16(5000)))).isNull()
        // NaN / negative / absurd dose rates (the DPU can emit NaN at 0 cps — known issue).
        assertThat(ScintiCoreProtocol.parseResponse(frame("RDS", f32(Float.NaN)))).isNull()
        assertThat(ScintiCoreProtocol.parseResponse(frame("RDS", f32(-1f)))).isNull()
        assertThat(ScintiCoreProtocol.parseResponse(frame("RDG", f32(1e30f)))).isNull()
        // Wrong sizes.
        assertThat(ScintiCoreProtocol.parseResponse(frame("RCS", u16(1), size = 17))).isNull()
        assertThat(ScintiCoreProtocol.parseResponse(frame("RHB"))).isNull() // 16-byte "RHB" is a request, not a bulk response
    }

    // ---- framer ----------------------------------------------------------------------------------------------------------

    private fun framesOf(framer: app.fieldtick.detector.framing.StreamFramer, chunks: List<ByteArray>): List<ByteArray> =
        chunks.flatMap { framer.feed(it) }.filterIsInstance<FramerOutput.Frame>().map { it.bytes }

    private fun List<ByteArray>.asLists() = map { it.toList() }

    @Test
    fun framerSplitsCoalescesAndResynchronises() {
        val framer = ScintiCoreFrameFramer()
        val a = ScintiCoreProtocol.encodeRequest(ScintiCoreProtocol.CMD_RUS)
        val b = ScintiCoreProtocol.encodeRequest(ScintiCoreProtocol.CMD_RCS, u16(5))
        // one byte at a time
        assertThat(framesOf(framer, a.map { byteArrayOf(it) } + b.map { byteArrayOf(it) }).asLists())
            .containsExactly(a.toList(), b.toList()).inOrder()
        // both frames in one packet, with leading garbage
        val combined = byteArrayOf(0x00, 0x24, 0x41) + a + b
        assertThat(framesOf(ScintiCoreFrameFramer(), listOf(combined)).asLists())
            .containsExactly(a.toList(), b.toList()).inOrder()
    }

    @Test
    fun framerHandlesRhbContainingSyncAndTerminatorBytesInData() {
        // A histogram block whose counts contain '$' and '\n' bytes must still frame as exactly one 518-byte frame.
        val payload = ByteArray(512)
        payload[0] = 0x24 // '$'
        payload[3] = 0x0A // '\n'
        payload[100] = 0x24
        val f = frame("RHB", payload, size = 518)
        val out = framesOf(ScintiCoreFrameFramer(), f.map { byteArrayOf(it) })
        assertThat(out).hasSize(1)
        assertThat(out[0].toList()).isEqualTo(f.toList())
    }

    @Test
    fun framerHoldsPartialFramesAndRecoversFromFalseSyncs() {
        val framer = ScintiCoreFrameFramer()
        val rus = ScintiCoreProtocol.encodeRequest(ScintiCoreProtocol.CMD_RUS)
        // half a frame, then garbage, then a full frame: the half is dropped on resync, the full one survives
        val stream = rus.copyOf(8) + byteArrayOf(0x24, 0x52, 0x48, 0x49) + rus
        val out = framesOf(framer, listOf(stream))
        assertThat(out.asLists()).containsExactly(rus.toList())
        // a truncated RHB-looking frame (false sync) must not wedge the stream
        val fakeRhb = "\$RHB".toByteArray() + ByteArray(600) { 0x41 }
        val out2 = framesOf(ScintiCoreFrameFramer(), listOf(fakeRhb + rus))
        assertThat(out2.asLists()).containsExactly(rus.toList())
    }

    @Test
    fun framerDiscardsBadHeaders() {
        val framer = ScintiCoreFrameFramer()
        val bad = byteArrayOf(0x24, 0x31, 0x32, 0x33) + ByteArray(12) // "$123…" — not upper-case
        val out = framer.feed(bad)
        assertWithMessage("bad header frames are discarded").that(out.filterIsInstance<FramerOutput.Frame>()).isEmpty()
        assertThat(out.filterIsInstance<FramerOutput.Discarded>().sumOf { it.bytes.size }).isGreaterThan(0)
    }
}