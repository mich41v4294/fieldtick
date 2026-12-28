package app.fieldtick.protocol

/**
 * Records carried in `VS.DATA_BUF`. Rates are in the device's native units:
 * count rate in cps, dose rate in R/h (≤4.14) or rem/h (4.15) — numerically identical for our
 * purposes; use [Units] to convert. `tsOffset10ms` is relative to the session's time anchor,
 * which is unreliable (see PLAN.md), so consumers should stamp records with receive time.
 */
sealed interface DataRecord {
    val seq: Int
    val eid: Int
    val gid: Int
    val tsOffset10ms: Int

    data class RealTime(
        override val seq: Int, override val tsOffset10ms: Int,
        val countRate: Double, val doseRate: Double,
        val countRateErrPct: Double, val doseRateErrPct: Double,
        val flags: Int, val realTimeFlags: Int,
    ) : DataRecord {
        override val eid = 0; override val gid = 0
        /** Flag bit 15, "old data": replayed history rather than a current measurement (see [OLD_DATA_FLAG]). */
        val oldData: Boolean get() = flags and OLD_DATA_FLAG != 0
    }

    data class Raw(
        override val seq: Int, override val tsOffset10ms: Int,
        val countRate: Double, val doseRate: Double,
    ) : DataRecord { override val eid = 0; override val gid = 1 }

    data class DoseRateDb(
        override val seq: Int, override val tsOffset10ms: Int,
        val count: Long, val countRate: Double, val doseRate: Double, val doseRateErrPct: Double, val flags: Int,
    ) : DataRecord {
        override val eid = 0; override val gid = 2
        /** Flag bit 15, "old data": replayed history rather than a current measurement (see [OLD_DATA_FLAG]). */
        val oldData: Boolean get() = flags and OLD_DATA_FLAG != 0
    }

    /**
     * A multi-sample block of DoseRateDB samples (`eid = 1, gid = 2`), expanded: sample i is stamped
     * `tsOffset10ms + i × periodTicks` (10 ms units, oldest first). This is how the detector replays the history it
     * recorded while no client was reading (reverse-engineered: cdump/radiacode PR #67 `docs/PROTOCOL.md` §8; the
     * period's unit is not confirmed on hardware).
     */
    data class DoseRateDbBlock(
        override val seq: Int, override val tsOffset10ms: Int,
        val periodTicks: Long,
        val samples: List<DoseRateDb>,
    ) : DataRecord { override val eid = 1; override val gid = 2 }

    data class Rare(
        override val seq: Int, override val tsOffset10ms: Int,
        val durationS: Long, val dose: Double, val temperatureC: Double, val chargePct: Double, val flags: Int,
    ) : DataRecord { override val eid = 0; override val gid = 3 }

    data class DoseCounter(
        override val seq: Int, override val tsOffset10ms: Int,
        val doseMicroRem: Long, val flags: Int,
    ) : DataRecord { override val eid = 0; override val gid = 4 }

    data class Event(
        override val seq: Int, override val tsOffset10ms: Int,
        val code: Int, val channelMask: Int, val flags: Int,
        /** Optional payload by channel id (e.g. COUNT_RATE for count-rate alarms). */
        val values: Map<Int, Double>,
    ) : DataRecord {
        override val eid = 0; override val gid = 7
        val kind: DeviceEventCode? get() = DeviceEventCode.of(code)
    }

    /** A record we consumed (layout known) but don't surface. */
    data class Skipped(
        override val seq: Int, override val eid: Int, override val gid: Int, override val tsOffset10ms: Int,
        val name: String,
    ) : DataRecord
}

/** Record flag bit 15: the record is replayed history ("old data"), not a current measurement. */
const val OLD_DATA_FLAG = 0x8000

data class DataBufResult(
    val records: List<DataRecord>,
    /** "complete" when every byte was consumed. */
    val stopReason: String,
    val stopOffset: Int,
    val totalBytes: Int,
) {
    val complete: Boolean get() = stopReason == COMPLETE
    val unreadBytes: Int get() = totalBytes - stopOffset

    companion object { const val COMPLETE = "complete" }
}

/**
 * Decodes DATA_BUF. Decoding stops (keeping earlier records) on: a sequence gap inside the
 * buffer, an unknown/unsupported record type, or truncation — never guess a record's size.
 */
class DataBufDecoder(private val config: DeviceConfig?) {

    fun decode(data: ByteArray): DataBufResult {
        val r = ByteReader(data)
        val out = mutableListOf<DataRecord>()
        var nextSeq = -1
        while (r.remaining >= 7) {
            val start = r.position
            val seq = r.u8()
            val eid = r.u8()
            val gid = r.u8()
            val ts = r.i32()
            if (nextSeq >= 0 && seq != nextSeq) {
                return DataBufResult(out, "sequence_jump(expected=$nextSeq,got=$seq)", start, data.size)
            }
            nextSeq = (seq + 1) and 0xFF
            try {
                val rec = decodeOne(r, seq, eid, gid, ts)
                    ?: return DataBufResult(out, "unknown_record(eid=$eid,gid=$gid)", start, data.size)
                if (rec is Stop) return DataBufResult(out, rec.reason, start, data.size)
                out += rec as DataRecord
            } catch (e: TruncatedException) {
                return DataBufResult(out, "truncated(eid=$eid,gid=$gid)", start, data.size)
            }
        }
        if (r.remaining > 0) return DataBufResult(out, "trailing_bytes(${r.remaining})", r.position, data.size)
        return DataBufResult(out, DataBufResult.COMPLETE, data.size, data.size)
    }

    private class Stop(val reason: String)

    private fun decodeOne(r: ByteReader, seq: Int, eid: Int, gid: Int, ts: Int): Any? {
        if (eid == 1) {
            // Fixed sizes as in cdump for the long-known kinds; others (fw 4.15 DoseCounter gid 4, MeasData gid 5 …)
            // take the size the device declares for that group — the same layout as a single record (PROTOCOL.md §8).
            // Before, an unknown kind stopped decoding the rest of the buffer (owner log: unknown_record(eid=1,gid=4)).
            val sampleSize = when (gid) {
                1 -> 8; 2 -> 16; 3 -> 14
                else -> config?.groups?.get(gid)?.takeIf { it.supported && !it.isEvent && it.channels.isNotEmpty() }
                    ?.channels?.sumOf { it.type.size } ?: return null
            }
            val n = r.u16()
            val period = r.u32() // sample period (10 ms units per PROTOCOL.md §8)
            if (gid == 2) {
                // DoseRateDB samples: count u32, count rate f32, dose rate f32, dose-rate error u16 (‰), flags u16.
                // Exactly n × 16 bytes, as for the skipped kinds: the block can't desynchronise what follows.
                val samples = List(n) { i ->
                    DataRecord.DoseRateDb(
                        seq, (ts + i * period).toInt(), r.u32(), r.f32().toDouble(), r.f32().toDouble(), r.u16() / 10.0, r.u16(),
                    )
                }
                return DataRecord.DoseRateDbBlock(seq, ts, period, samples)
            }
            r.skip(n * sampleSize)
            return DataRecord.Skipped(seq, eid, gid, ts, "samples")
        }
        if (eid != 0) return null

        val schema = config?.groups?.get(gid)
        if (schema != null) {
            if (!schema.supported) return Stop("unsupported_schema(gid=$gid,${schema.problem})")
            return if (schema.isEvent) decodeEvent(r, seq, ts, schema) else decodeDeclared(r, seq, ts, schema)
        }
        return decodeLegacy(r, seq, gid, ts)
    }

    private fun decodeDeclared(r: ByteReader, seq: Int, ts: Int, s: GroupSchema): DataRecord {
        val v = HashMap<Int, Double>(s.channels.size)
        for (ch in s.channels) v[ch.id] = ch.read(r)
        fun d(id: Int) = v[id] ?: Double.NaN
        fun i(id: Int) = v[id]?.toLong()?.toInt() ?: 0
        return when (s.name) {
            "GRP_RealTimeData" -> DataRecord.RealTime(
                seq, ts, d(ChannelId.COUNT_RATE), d(ChannelId.DOSE_RATE),
                d(ChannelId.COUNT_RATE_ERR), d(ChannelId.DOSE_RATE_ERR),
                i(ChannelId.FLAGS), i(ChannelId.REAL_TIME_FLAGS),
            )
            "GRP_RawData" -> DataRecord.Raw(seq, ts, d(ChannelId.COUNT_RATE), d(ChannelId.DOSE_RATE))
            "GRP_DoseRateDB" -> DataRecord.DoseRateDb(
                seq, ts, v[ChannelId.COUNT]?.toLong() ?: 0, d(ChannelId.COUNT_RATE), d(ChannelId.DOSE_RATE),
                d(ChannelId.DOSE_RATE_ERR), i(ChannelId.FLAGS),
            )
            "GRP_RareData" -> DataRecord.Rare(
                seq, ts, v[ChannelId.DURATION]?.toLong() ?: 0, d(ChannelId.DOSE), d(ChannelId.TEMPERATURE),
                d(ChannelId.CHARGE_LEVEL), i(ChannelId.FLAGS),
            )
            "GRP_DoseCounter" -> DataRecord.DoseCounter(seq, ts, v[ChannelId.DOSE_COUNTER]?.toLong() ?: 0, i(ChannelId.FLAGS))
            else -> DataRecord.Skipped(seq, 0, s.id, ts, s.name)
        }
    }

    /**
     * Events: fixed `[u8 event][u8 mask][u16 flags]` prefix, then the optional channels declared
     * after the prefix, each present when its bit (in declaration order) is set in the mask.
     * A count-rate alarm uses mask 0b0011 (rate + error), a dose-rate alarm 0b1100.
     */
    private fun decodeEvent(r: ByteReader, seq: Int, ts: Int, s: GroupSchema): Any {
        val prefix = s.channels.take(3).map { it.id }
        if (prefix != listOf(ChannelId.EVENT, ChannelId.EVENT_CHN_MASK, ChannelId.FLAGS)) {
            return Stop("unexpected_event_prefix($prefix)")
        }
        val code = r.u8()
        val mask = r.u8()
        val flags = r.u16()
        val optional = s.channels.drop(3)
        if (optional.size < 32 && (mask ushr optional.size) != 0) return Stop("unsupported_event_mask(0x%02x)".format(mask))
        val values = HashMap<Int, Double>()
        optional.forEachIndexed { bit, ch -> if (mask and (1 shl bit) != 0) values[ch.id] = ch.read(r) }
        return DataRecord.Event(seq, ts, code, mask, flags, values)
    }

    /** Layouts used by cdump/radiacode for firmware that doesn't declare a group. */
    private fun decodeLegacy(r: ByteReader, seq: Int, gid: Int, ts: Int): Any? = when (gid) {
        0 -> DataRecord.RealTime(
            seq, ts, r.f32().toDouble(), r.f32().toDouble(), r.u16() / 10.0, r.u16() / 10.0, r.u16(), r.u8(),
        )
        1 -> DataRecord.Raw(seq, ts, r.f32().toDouble(), r.f32().toDouble())
        2 -> DataRecord.DoseRateDb(seq, ts, r.u32(), r.f32().toDouble(), r.f32().toDouble(), r.u16() / 10.0, r.u16())
        3 -> DataRecord.Rare(seq, ts, r.u32(), r.f32().toDouble(), r.i16() * 0.01 - 20.0, r.u16() / 100.0, r.u16())
        // gid 4 changed meaning between firmwares (UserData <IffHH> vs DoseCounter <IH>); never guess.
        4 -> Stop("undeclared_group4")
        5 -> { r.skip(16); DataRecord.Skipped(seq, 0, gid, ts, "legacy_g$gid") } // <IffHH>
        6 -> { r.skip(6); DataRecord.Skipped(seq, 0, gid, ts, "accel") }
        7 -> {
            val code = r.u8(); val mask = r.u8(); val flags = r.u16()
            when (mask) {
                0 -> DataRecord.Event(seq, ts, code, mask, flags, emptyMap())
                3 -> DataRecord.Event(seq, ts, code, mask, flags, mapOf(ChannelId.COUNT_RATE to r.f32().toDouble(), ChannelId.COUNT_RATE_ERR to r.u16() / 10.0))
                12 -> DataRecord.Event(seq, ts, code, mask, flags, mapOf(ChannelId.DOSE_RATE to r.f32().toDouble(), ChannelId.DOSE_RATE_ERR to r.u16() / 10.0))
                else -> Stop("unsupported_event_mask(0x%02x)".format(mask))
            }
        }
        8, 9 -> { r.skip(6); DataRecord.Skipped(seq, 0, gid, ts, "raw_rate_g$gid") }
        else -> null
    }
}
