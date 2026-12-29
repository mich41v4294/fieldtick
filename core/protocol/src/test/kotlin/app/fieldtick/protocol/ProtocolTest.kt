package app.fieldtick.protocol

import app.fieldtick.codec.hexToBytes
import app.fieldtick.codec.toHex
import com.google.common.truth.Truth.assertThat
import kotlin.random.Random
import org.junit.Assert.assertThrows
import org.junit.Test

private fun fixture(name: String): String =
    ProtocolTest::class.java.getResource("/fixtures/$name")!!.readText(Charsets.UTF_8)

class ProtocolTest {

    // ---- framing -------------------------------------------------------------------------

    @Test
    fun buildRequestMatchesReferenceBytes() {
        // ha-radiacode test_build_command_no_args: SET_TIME, seq 3, no args.
        assertThat(Framing.buildRequest(Cmd.SET_TIME, 3).toHex()).isEqualTo("04000000040a0083")
        // seq wraps at 32
        assertThat(Framing.buildRequest(Cmd.GET_VERSION, 33).toHex()).isEqualTo("040000000a000081")
        // args appended, length counts header + args
        assertThat(Framing.buildRequest(Cmd.RD_VIRT_STRING, 0, ByteWriter().i32(VS.DATA_BUF).toByteArray()).toHex())
            .isEqualTo("080000002608008000010000")
    }

    @Test
    fun chunkingIs18Bytes() {
        val chunks = Framing.chunk(ByteArray(40) { it.toByte() })
        assertThat(chunks.map { it.size }).containsExactly(18, 18, 4).inOrder()
    }

    @Test
    fun assemblerHandlesSplitHeaderAndBody() {
        val body = ByteWriter().u16(Cmd.GET_VERSION).u8(0).u8(0x85).bytes(ByteArray(30) { 7 }).toByteArray()
        val frame = ByteWriter().i32(body.size).bytes(body).toByteArray()
        val a = ResponseAssembler()
        // header split across the first two notifications
        assertThat(a.feed(frame.copyOfRange(0, 2))).isEqualTo(ResponseAssembler.Result.NeedMore)
        assertThat(a.feed(frame.copyOfRange(2, 20))).isEqualTo(ResponseAssembler.Result.NeedMore)
        val done = a.feed(frame.copyOfRange(20, frame.size))
        assertThat(done).isInstanceOf(ResponseAssembler.Result.Complete::class.java)
        assertThat((done as ResponseAssembler.Result.Complete).body).isEqualTo(body)
        assertThat(Framing.parseResponseBody(done.body, Cmd.GET_VERSION, 5)).hasLength(30)
    }

    @Test
    fun assemblerRejectsOverflowAndImplausibleLength() {
        val a = ResponseAssembler()
        assertThat(a.feed(ByteWriter().i32(4).bytes(ByteArray(10)).toByteArray()))
            .isInstanceOf(ResponseAssembler.Result.Error::class.java)
        assertThat(a.feed(ByteWriter().i32(0x7FFFFFFF).toByteArray()))
            .isInstanceOf(ResponseAssembler.Result.Error::class.java)
    }

    @Test
    fun echoMismatchIsDetected() {
        val body = ByteWriter().u16(Cmd.GET_VERSION).u8(0).u8(0x84).toByteArray()
        assertThrows(EchoMismatchException::class.java) { Framing.parseResponseBody(body, Cmd.GET_VERSION, 5) }
    }

    @Test
    fun virtualStringToleratesSingleTrailingNulOnly() {
        val ok = ByteWriter().i32(1).i32(3).bytes(byteArrayOf(1, 2, 3, 0)).toByteArray()
        assertThat(Framing.parseVirtualString(ok).toList()).containsExactly(1.toByte(), 2.toByte(), 3.toByte()).inOrder()
        val bad = ByteWriter().i32(1).i32(3).bytes(byteArrayOf(1, 2, 3, 0, 0)).toByteArray()
        assertThrows(ProtocolException::class.java) { Framing.parseVirtualString(bad) }
        val rejected = ByteWriter().i32(0).i32(0).toByteArray()
        assertThrows(DeviceRejectedException::class.java) { Framing.parseVirtualString(rejected) }
    }

    @Test
    fun firmwareVersionParses() {
        val p = ByteWriter().u16(1).u16(4).u8(3).bytes("abc".toByteArray())
            .u16(15).u16(4).u8(21).bytes("Oct 15 2026 10:18:57\u0000".toByteArray()).toByteArray()
        val v = FirmwareVersion.parse(p)
        assertThat(v.display).isEqualTo("4.15")
        assertThat(v.build).isEqualTo("Oct 15 2026 10:18:57")
        assertThat(v.atLeast(4, 8)).isTrue()
        assertThat(v.copy(minor = 7).atLeast(4, 8)).isFalse()
        assertThat(v.copy(major = 5, minor = 0).atLeast(4, 8)).isTrue()
    }

    // ---- configuration ---------------------------------------------------------------------

    @Test
    fun parsesRc110Firmware415Declarations() {
        val c = DeviceConfig.parse(fixture("config-rc110-4.15.txt"))
        assertThat(c.specFormatVersion).isEqualTo(1)
        assertThat(c.groups.keys).containsAtLeast(0, 1, 2, 3, 4, 5, 7)
        assertThat(c.groups.values.all { it.supported }).isTrue()
        val rt = c.groups.getValue(0)
        assertThat(rt.channels.map { it.id }).containsExactly(3, 4, 16, 5, 0, 17).inOrder()
        assertThat(rt.channels.last().type).isEqualTo(WireType.U16) // 4.15 widened real-time flags
        assertThat(rt.channels[1].unit).isEqualTo("rem/h")
        val ev = c.groups.getValue(7)
        assertThat(ev.isEvent).isTrue()
        assertThat(ev.channels.drop(3).map { it.id }).containsExactly(3, 16, 4, 5, 6, 7, 8, 9).inOrder()
    }

    @Test
    fun parsesRc103Firmware414Declarations() {
        val c = DeviceConfig.parse(fixture("config-rc103-4.14.txt"))
        assertThat(c.groups.values.all { it.supported }).isTrue()
        assertThat(c.groups.getValue(0).channels.last().type).isEqualTo(WireType.U8)
        assertThat(c.groups.getValue(4).name).isEqualTo("GRP_DoseCounter")
    }

    @Test
    fun bundledConfigLoads() {
        assertThat(DeviceConfig.bundled415().groups).isNotEmpty()
    }

    @Test
    fun unknownWireTypeMarksGroupUnsupported() {
        val c = DeviceConfig.parse(
            """
            [DataStructure]
            [[GRP_RealTimeData]]
            Id=0
            [[[CHN_CountRate]]]
            Id=3
            DType=42
            """.trimIndent(),
        )
        assertThat(c.groups.getValue(0).supported).isFalse()
        val r = DataBufDecoder(c).decode("0000000000000000000000".hexToBytes())
        assertThat(r.complete).isFalse()
        assertThat(r.stopReason).startsWith("unsupported_schema")
    }

    // ---- DATA_BUF ----------------------------------------------------------------------------

    private val captured414 = listOf(
        // Exact 22-byte RealTimeData records from an RC-103G / FW 4.14 capture (ha-radiacode tests, MIT).
        Triple("fd000078dfffff8fb83b41e56989372b009600400000", 11.732558250427246, 0x0040),
        Triple("0b00007dfeffff6666464144dd8737b2009902404000", 12.399999618530273, 0x4040),
        Triple("780000e74800007ae838413f918e372a009600404000", 11.556756973266602, 0x4040),
    )

    @Test
    fun capturedRealTimeRecordsDecodeWithLegacyAndDeclaredLayouts() {
        val decoders = listOf(DataBufDecoder(null), DataBufDecoder(DeviceConfig.parse(fixture("config-rc103-4.14.txt"))))
        for (decoder in decoders) for ((hex, cps, flags) in captured414) {
            val r = decoder.decode(hex.hexToBytes())
            assertThat(r.complete).isTrue()
            val rt = r.records.single() as DataRecord.RealTime
            assertThat(rt.countRate).isWithin(1e-6).of(cps)
            assertThat(rt.flags).isEqualTo(flags)
            assertThat(rt.realTimeFlags).isEqualTo(0)
        }
        val first = DataBufDecoder(null).decode(captured414[0].first.hexToBytes()).records.single() as DataRecord.RealTime
        assertThat(first.tsOffset10ms).isEqualTo(-8328)
        assertThat(first.countRateErrPct).isWithin(1e-9).of(4.3)
        assertThat(first.doseRateErrPct).isWithin(1e-9).of(15.0)
        assertThat(Units.doseRateToMicroSvH(first.doseRate)).isWithin(1e-6).of(0.16380983652197756)
    }

    private fun realTime415(seq: Int, cps: Float, dose: Float) =
        ByteWriter().u8(seq).u8(0).u8(0).i32(3200).f32(cps).f32(dose).u16(42).u16(150).u16(0x40).u16(0x1234).toByteArray()

    @Test
    fun capturedCountAlarmEventKeepsAlignment() {
        // Exact captured count-rate alarm event (mask 3 → rate + error), then a synthetic record.
        val event = "5d00077b0c0000140340110b67a0413100".hexToBytes()
        val following414 = ByteWriter().u8(94).u8(0).u8(0).i32(3200).f32(12.5f).f32(2e-5f)
            .u16(15).u16(20).u16(0).u8(0).toByteArray()
        for (decoder in listOf(DataBufDecoder(null), DataBufDecoder(DeviceConfig.parse(fixture("config-rc103-4.14.txt"))))) {
            val r = decoder.decode(event + following414)
            assertThat(r.stopReason).isEqualTo(DataBufResult.COMPLETE)
            val ev = r.records[0] as DataRecord.Event
            assertThat(ev.kind).isEqualTo(DeviceEventCode.COUNT_RATE_ALARM1)
            assertThat(ev.channelMask).isEqualTo(3)
            assertThat(ev.flags).isEqualTo(0x1140)
            assertThat(ev.values.getValue(ChannelId.COUNT_RATE)).isWithin(0.001).of(20.05)
            assertThat((r.records[1] as DataRecord.RealTime).countRate).isWithin(1e-6).of(12.5)
        }
    }

    /** An `eid = 1, gid = 2` block of [n] DoseRateDB samples starting at [ts] (10 ms units), [period] apart. */
    private fun doseRateDbBlock(seq: Int, ts: Int, period: Long, n: Int, flags: Int = 0x9000): ByteArray {
        val w = ByteWriter().u8(seq).u8(1).u8(2).i32(ts).u16(n).u32(period)
        repeat(n) { i -> w.u32(100L + i).f32(10f + i).f32(1e-5f * (i + 1)).u16(55).u16(flags) }
        return w.toByteArray()
    }

    @Test
    fun doseRateDbHistoryBlocksAreExpandedWithPerSampleTimes() {
        val c = DeviceConfig.parse(fixture("config-rc110-4.15.txt"))
        val r = DataBufDecoder(c).decode(realTime415(6, 33f, 4e-5f) + doseRateDbBlock(7, ts = -60_000, period = 100, n = 3) + realTime415(8, 34f, 4e-5f))
        assertThat(r.complete).isTrue()
        val block = r.records[1] as DataRecord.DoseRateDbBlock
        assertThat(block.samples.map { it.tsOffset10ms }).containsExactly(-60_000, -59_900, -59_800).inOrder()
        assertThat(block.samples.map { it.count }).containsExactly(100L, 101L, 102L).inOrder()
        assertThat(block.samples[2].countRate).isWithin(1e-6).of(12.0)
        assertThat(block.samples[0].doseRateErrPct).isWithin(1e-9).of(5.5)
        assertThat(block.samples.all { it.oldData }).isTrue()
        // The record after the block still decodes: the block consumed exactly n × 16 bytes.
        assertThat((r.records[2] as DataRecord.RealTime).countRate).isWithin(1e-6).of(34.0)
        assertThat((r.records[0] as DataRecord.RealTime).oldData).isFalse()
    }

    @Test
    fun aDoseCounterSampleBlockUsesTheDeclaredLayoutAndDoesNotEndTheBuffer() {
        // fw 4.15 declares GRP_DoseCounter (gid 4) as u32 counter + u16 flags = 6 bytes per sample.
        val c = DeviceConfig.parse(fixture("config-rc110-4.15.txt"))
        val block = ByteWriter().u8(7).u8(1).u8(4).i32(-500).u16(2).u32(100)
            .u32(1234).u16(0x9000).u32(1240).u16(0x9000).toByteArray()
        val r = DataBufDecoder(c).decode(realTime415(6, 33f, 4e-5f) + block + realTime415(8, 34f, 4e-5f))
        assertThat(r.complete).isTrue()
        assertThat((r.records[1] as DataRecord.Skipped).gid).isEqualTo(4)
        assertThat((r.records[2] as DataRecord.RealTime).countRate).isWithin(1e-6).of(34.0)
        // Without the declaration the size is unknown: stop rather than guess.
        assertThat(DataBufDecoder(null).decode(block).stopReason).startsWith("unknown_record(eid=1,gid=4)")
    }

    @Test
    fun aTruncatedHistoryBlockStopsDecodingWithoutGuessing() {
        val full = doseRateDbBlock(7, ts = -100, period = 100, n = 4)
        val r = DataBufDecoder(null).decode(full.copyOf(full.size - 5))
        assertThat(r.records).isEmpty()
        assertThat(r.stopReason).startsWith("truncated")
    }

    @Test
    fun firmware415RealTimeUsesWideFlags() {
        val c = DeviceConfig.parse(fixture("config-rc110-4.15.txt"))
        val r = DataBufDecoder(c).decode(realTime415(7, 33f, 4e-5f) + realTime415(8, 34f, 4e-5f))
        assertThat(r.complete).isTrue()
        val rt = r.records.map { it as DataRecord.RealTime }
        assertThat(rt.map { it.realTimeFlags }).containsExactly(0x1234, 0x1234)
        assertThat(rt[0].countRateErrPct).isWithin(1e-9).of(4.2)
    }

    @Test
    fun doseAlarmEventWithMask12Decodes() {
        val c = DeviceConfig.parse(fixture("config-rc110-4.15.txt"))
        val ev = ByteWriter().u8(1).u8(0).u8(7).i32(0).u8(9).u8(12).u16(0).f32(1.5e-4f).u16(77).toByteArray()
        val r = DataBufDecoder(c).decode(ev + realTime415(2, 1f, 1f))
        assertThat(r.complete).isTrue()
        val e = r.records[0] as DataRecord.Event
        assertThat(e.kind).isEqualTo(DeviceEventCode.DOSE_RATE_ALARM1)
        assertThat(Units.doseRateToMicroSvH(e.values.getValue(ChannelId.DOSE_RATE))).isWithin(1e-3).of(1.5)
        assertThat(e.values.getValue(ChannelId.DOSE_RATE_ERR)).isWithin(1e-9).of(7.7)
    }

    @Test
    fun unknownEventMaskStopsInsteadOfGuessing() {
        val ev = ByteWriter().u8(1).u8(0).u8(7).i32(0).u8(9).u8(0x40).u16(0).toByteArray()
        val r = DataBufDecoder(null).decode(ev + realTime415(2, 1f, 1f))
        assertThat(r.records).isEmpty()
        assertThat(r.stopReason).startsWith("unsupported_event_mask")
    }

    @Test
    fun rareDataAndDoseCounterDecodeWithScaling() {
        val c = DeviceConfig.parse(fixture("config-rc110-4.15.txt"))
        val rare = ByteWriter().u8(0).u8(0).u8(3).i32(100).i32(600).f32(1e-3f)
            .u16(((25.5 + 20) * 100).toInt()).u16(8700).u16(0).toByteArray()
        val counter = ByteWriter().u8(1).u8(0).u8(4).i32(100).i32(123456).u16(0).toByteArray()
        val r = DataBufDecoder(c).decode(rare + counter)
        assertThat(r.complete).isTrue()
        val rd = r.records[0] as DataRecord.Rare
        assertThat(rd.temperatureC).isWithin(1e-6).of(25.5)
        assertThat(rd.chargePct).isWithin(1e-6).of(87.0)
        assertThat(Units.doseToMicroSv(rd.dose)).isWithin(1e-3).of(10.0)
        assertThat((r.records[1] as DataRecord.DoseCounter).doseMicroRem).isEqualTo(123456)
    }

    @Test
    fun sequenceJumpAndTruncationKeepEarlierRecords() {
        val jump = DataBufDecoder(null).decode(captured414[0].first.hexToBytes() + realTime415(9, 1f, 1f))
        assertThat(jump.records).hasSize(1)
        assertThat(jump.stopReason).startsWith("sequence_jump")

        val c = DeviceConfig.parse(fixture("config-rc110-4.15.txt"))
        val full = realTime415(1, 1f, 1f) + realTime415(2, 1f, 1f)
        val cut = DataBufDecoder(c).decode(full.copyOf(full.size - 3))
        assertThat(cut.records).hasSize(1)
        assertThat(cut.stopReason).startsWith("truncated")
    }

    @Test
    fun emptyBufferIsCompleteAndSampleBlocksAreSkipped() {
        assertThat(DataBufDecoder(null).decode(ByteArray(0)).complete).isTrue()
        val block = ByteWriter().u8(5).u8(1).u8(1).i32(0).u16(2).i32(500).bytes(ByteArray(16)).toByteArray()
        val r = DataBufDecoder(null).decode(block + ByteWriter().u8(6).u8(0).u8(1).i32(0).f32(1f).f32(2f).toByteArray())
        assertThat(r.complete).isTrue()
        assertThat(r.records.last()).isInstanceOf(DataRecord.Raw::class.java)
    }

    // ---- spectrum ----------------------------------------------------------------------------

    @Test
    fun capturedSpectrumPrefixDecodesAndIsMarkedTruncated() {
        // 32-byte prefix of a real RC spectrum (ha-radiacode research notes): header, two empty
        // groups, then a 5-value uint8 group 17, 8, 30, 125, 244.
        val s = SpectrumDecoder.decode("74190000a6958d40db03184034f5b43900000000510011081e7df44201464108".hexToBytes(), 1)
        assertThat(s.durationS).isEqualTo(0x1974)
        assertThat(s.counts.take(5)).containsExactly(17L, 8L, 30L, 125L, 244L).inOrder()
        assertThat(s.truncated).isTrue()
    }

    @Test
    fun spectrumV1RoundTripsIncludingLargeDeltas() {
        val rnd = Random(1)
        val counts = LongArray(1024) { i ->
            when {
                i < 10 -> 0
                i % 97 == 0 -> 5_000_000L + rnd.nextLong(0, 3_000_000_000L)
                i % 13 == 0 -> rnd.nextLong(0, 70_000)
                else -> rnd.nextLong(0, 300)
            }
        }
        val bytes = SpectrumDecoder.encodeV1(3600, 1f, 2.5f, 3e-4f, counts)
        val s = SpectrumDecoder.decode(bytes, 1)
        assertThat(s.truncated).isFalse()
        assertThat(s.counts.toList()).isEqualTo(counts.toList())
        assertThat(s.energyKeV(100)).isWithin(1e-3).of(1 + 250 + 3e-4 * 10000)
    }

    @Test
    fun spectrumV0AndOverflow() {
        val w = ByteWriter().u32(10).f32(0f).f32(3f).f32(0f)
        repeat(1024) { w.u32(it.toLong()) }
        val s = SpectrumDecoder.decode(w.toByteArray(), 0)
        assertThat(s.truncated).isFalse()
        assertThat(s.counts[1023]).isEqualTo(1023)
        w.u32(1)
        assertThrows(ProtocolException::class.java) { SpectrumDecoder.decode(w.toByteArray(), 0) }
    }

    @Test
    fun legacyDecoderRefusesToGuessGroup4() {
        val counter = ByteWriter().u8(1).u8(0).u8(4).i32(0).i32(5).u16(0).toByteArray()
        val r = DataBufDecoder(null).decode(counter)
        assertThat(r.records).isEmpty()
        assertThat(r.stopReason).isEqualTo("undeclared_group4")
    }

    @Test
    fun assemblerSkipsChunksThatAreNotTheExpectedReply() {
        val a = ResponseAssembler(expectedEcho = Framing.echo(Cmd.RD_VIRT_STRING, 4))
        assertThat(a.feed(ByteArray(20) { 0x20 })).isEqualTo(ResponseAssembler.Result.Skipped)
        val body = ByteWriter().u16(Cmd.RD_VIRT_STRING).u8(0).u8(0x84).i32(1).i32(0).toByteArray()
        assertThat(a.feed(ByteWriter().i32(body.size).bytes(body).toByteArray()))
            .isInstanceOf(ResponseAssembler.Result.Complete::class.java)
    }

    @Test
    fun spectrumFormatDetection() {
        val counts = LongArray(1024) { (it % 50).toLong() }
        val (v, s) = SpectrumDecoder.decodeDetectingFormat(SpectrumDecoder.encodeV1(5, 0f, 3f, 0f, counts))
        assertThat(v).isEqualTo(1)
        assertThat(s.counts.toList()).isEqualTo(counts.toList())
    }

    @Test
    fun truncatedRepliesAreProtocolExceptions() {
        assertThrows(ProtocolException::class.java) { FirmwareVersion.parse(byteArrayOf(1, 0)) }
    }

    @Test
    fun units() {
        assertThat(Units.doseRateToMicroSvH(1e-5)).isWithin(1e-12).of(0.1)
        assertThat(Units.doseRateToMicroRH(1e-5)).isWithin(1e-9).of(10.0)
        assertThat(DeviceIdentity("RC-110-000042", FirmwareVersion(4, 1, "", 4, 15, "")).model).isEqualTo("RC-110")
        assertThat(DeviceIdentity("RC-103G-000001", FirmwareVersion(4, 1, "", 4, 15, "")).cpsPerMicroSvH).isEqualTo(40.0)
    }
}
