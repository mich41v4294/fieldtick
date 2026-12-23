package app.fieldtick.protocol

import kotlin.math.max

data class Spectrum(
    val durationS: Long,
    val a0: Double,
    val a1: Double,
    val a2: Double,
    val counts: LongArray,
    /** True when fewer than [CHANNELS] channels arrived — treat as unusable. */
    val truncated: Boolean,
) {
    fun energyKeV(channel: Int): Double = a0 + a1 * channel + a2 * channel.toDouble() * channel
    val totalCounts: Long get() = counts.sum()

    override fun equals(other: Any?): Boolean = other is Spectrum && durationS == other.durationS &&
        a0 == other.a0 && a1 == other.a1 && a2 == other.a2 && counts.contentEquals(other.counts) && truncated == other.truncated

    override fun hashCode(): Int = counts.contentHashCode() * 31 + durationS.hashCode()

    companion object { const val CHANNELS = 1024 }
}

/**
 * Spectrum payload: `[u32 duration_s][f32 a0][f32 a1][f32 a2]` then counts.
 *
 * Format 0: one u32 per channel.
 * Format 1: groups of `u16 (n << 4 | vlen)` followed by n values:
 *  vlen 0 = zero, 1 = u8 absolute, 2 = i8 delta, 3 = i16 delta, 4 = 24-bit signed delta (3 bytes,
 *  no padding), 5 = u32 absolute. Deltas wrap at 32 bits. Empty groups consume their header only.
 * (vlen 4/5 semantics follow BecqMoni/ha-radiacode, which fixed older cdump behaviour.)
 */
object SpectrumDecoder {
    fun decode(data: ByteArray, formatVersion: Int): Spectrum {
        val r = ByteReader(data)
        val duration = r.u32()
        val a0 = r.f32().toDouble()
        val a1 = r.f32().toDouble()
        val a2 = r.f32().toDouble()
        if (!a0.isFinite() || !a1.isFinite() || !a2.isFinite()) throw ProtocolException("non-finite calibration")
        val counts = LongArray(Spectrum.CHANNELS)
        var n = 0
        var truncated = false
        when (formatVersion) {
            0 -> {
                if (r.remaining > Spectrum.CHANNELS * 4) throw ProtocolException("more than 1024 channels")
                while (r.remaining >= 4) counts[n++] = r.u32()
                truncated = r.remaining != 0
            }
            1 -> {
                var last = 0L
                loop@ while (r.remaining > 0) {
                    if (r.remaining < 2) {
                        if (n == Spectrum.CHANNELS) throw ProtocolException("trailing data after 1024 channels")
                        truncated = true; break
                    }
                    val group = r.u16()
                    val cnt = group ushr 4
                    val vlen = group and 0x0F
                    if (vlen > 5) throw ProtocolException("unsupported vlen=$vlen")
                    if (n + cnt > Spectrum.CHANNELS) throw ProtocolException("more than 1024 channels")
                    for (k in 0 until cnt) {
                        val need = VALUE_SIZES[vlen]
                        if (r.remaining < need) { truncated = true; break }
                        val v = when (vlen) {
                            0 -> 0L
                            1 -> r.u8().toLong()
                            2 -> (last + r.i8()) and 0xFFFF_FFFFL
                            3 -> (last + r.i16()) and 0xFFFF_FFFFL
                            4 -> {
                                val lo = r.u8(); val mid = r.u8(); val hi = r.i8()
                                (last + ((hi shl 16) or (mid shl 8) or lo)) and 0xFFFF_FFFFL
                            }
                            else -> r.u32()
                        }
                        last = v
                        counts[n++] = v
                    }
                    if (truncated) break@loop
                }
            }
            else -> throw ProtocolException("unsupported spectrum format $formatVersion")
        }
        truncated = truncated || n < Spectrum.CHANNELS
        return Spectrum(duration, a0, a1, a2, if (n == Spectrum.CHANNELS) counts else counts.copyOf(max(n, 0)), truncated)
    }

    private val VALUE_SIZES = intArrayOf(0, 1, 1, 2, 3, 4)

    /**
     * Picks the encoding when the device configuration (SpecFormatVersion) is unavailable:
     * accepts only a format that decodes to exactly 1024 channels with nothing left over.
     */
    fun decodeDetectingFormat(data: ByteArray): Pair<Int, Spectrum> {
        val ok = (0..1).mapNotNull { v ->
            runCatching { decode(data, v) }.getOrNull()?.takeIf { !it.truncated }?.let { v to it }
        }
        return when (ok.size) {
            1 -> ok.single()
            0 -> throw ProtocolException("no spectrum format decodes completely")
            else -> throw ProtocolException("ambiguous spectrum format")
        }
    }

    /** Format-1 encoder (used by the simulator and round-trip tests). */
    fun encodeV1(durationS: Long, a0: Float, a1: Float, a2: Float, counts: LongArray): ByteArray {
        val w = ByteWriter(16 + counts.size * 2).u32(durationS).f32(a0).f32(a1).f32(a2)
        var i = 0
        var last = 0L
        while (i < counts.size) {
            // choose the encoding for counts[i], then extend the run while the same encoding fits
            fun kind(prev: Long, v: Long): Int {
                if (v == 0L) return 0
                val d = v - prev
                return when {
                    d in -128..127 -> 2
                    d in -32768..32767 -> 3
                    d in -8_388_608..8_388_607 -> 4
                    else -> 5
                }
            }
            val k = kind(last, counts[i])
            var j = i
            var prev = last
            val vals = mutableListOf<Long>()
            while (j < counts.size && vals.size < 0xFFF && kind(prev, counts[j]) == k) {
                vals += counts[j]; prev = counts[j]; j++
            }
            w.u16((vals.size shl 4) or k)
            var p = last
            for (v in vals) {
                when (k) {
                    0 -> Unit
                    2 -> w.u8((v - p).toInt())
                    3 -> w.u16((v - p).toInt())
                    4 -> { val d = (v - p).toInt(); w.u8(d); w.u8(d ushr 8); w.u8(d ushr 16) }
                    5 -> w.u32(v)
                }
                p = v
            }
            last = p
            i = j
        }
        return w.toByteArray()
    }
}
