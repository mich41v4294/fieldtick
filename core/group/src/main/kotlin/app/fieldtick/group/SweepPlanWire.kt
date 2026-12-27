package app.fieldtick.group

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater

/** The plan does not fit into [SweepPlanWire.MAX_TOTAL_BYTES] even compressed and split: the UI says "too detailed to share, increase the line spacing". */
class SweepPlanTooDetailedException(val encodedBytes: Int, val maxBytes: Int) :
    IllegalArgumentException("sweep plan too detailed to share: $encodedBytes of $maxBytes bytes")

/**
 * Wire form of a [SweepPlan] (protocol v2): polygon as zig-zag varint deltas on a ~0.5 m grid, `params` kept as the
 * `key=value` lines it is (foreign keys byte for byte) except that a `p=` value that is base64url text is stored as its
 * binary (25 % less), all of it deflated. A plan larger than [PART_BYTES] is sent as several `SweepPlanPart` events.
 */
object SweepPlanWire {
    private const val FORMAT = 1
    /** Grid of the polygon deltas in 1e-7 degrees: 5e-6 degrees, 0.55 m of latitude. */
    const val GRID_E7 = 50
    const val MAX_PARAMS_CHARS = 250_000
    const val MAX_POLY_POINTS = 2_000
    /** Compressed bytes in one event (the event payload limit is 30 000). */
    const val PART_BYTES = 24_000
    const val MAX_PARTS = 7
    const val MAX_TOTAL_BYTES = PART_BYTES * MAX_PARTS
    private const val MAX_INFLATED = 800_000

    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private val b64d = Base64.getUrlDecoder()

    /** Uncompressed packed form (also what the size measurements compare). */
    fun pack(plan: SweepPlan, compactParams: Boolean = true): ByteArray {
        require(plan.polygon.size <= MAX_POLY_POINTS) { "polygon too large" }
        require(plan.params.length <= MAX_PARAMS_CHARS) { "params too large" }
        val w = ByteWriter(1024).u8(FORMAT).str(plan.planId).varint(plan.spacingM).varint(plan.bearingDeg).varint(plan.lineCount).varint(plan.polygon.size)
        if (plan.polygon.isNotEmpty()) {
            val e7 = plan.polygon.map { Math.round(it.first * 1e7) to Math.round(it.second * 1e7) }
            w.i32(e7[0].first.toInt()).i32(e7[0].second.toInt())
            var pg = 0L; var po = 0L
            for (i in 1 until e7.size) {
                val gl = Math.floorDiv(e7[i].first - e7[0].first + GRID_E7 / 2, GRID_E7.toLong())
                val go = Math.floorDiv(e7[i].second - e7[0].second + GRID_E7 / 2, GRID_E7.toLong())
                w.svarint(gl - pg).svarint(go - po); pg = gl; po = go
            }
        }
        if (plan.params.isEmpty()) w.varint(0) else {
            val lines = plan.params.split('\n')
            w.varint(lines.size)
            for (line in lines) {
                val v = if (compactParams && line.startsWith("p=")) binaryOf(line.substring(2)) else null
                if (v != null) w.u8(1).bytes(v) else w.u8(0).bytes(line.toByteArray(Charsets.UTF_8))
            }
        }
        return w.toByteArray()
    }

    private fun binaryOf(text: String): ByteArray? {
        if (text.length < 16) return null
        return try { b64d.decode(text).takeIf { b64.encodeToString(it) == text } } catch (e: IllegalArgumentException) { null }
    }

    fun unpack(b: ByteArray): SweepPlan? = try {
        val r = ByteReader(b)
        if (r.u8() != FORMAT) null else {
            val id = r.str(64); val sp = r.varintInt(100_000); val br = r.varintInt(360); val lc = r.varintInt(100_000); val n = r.varintInt(MAX_POLY_POINTS)
            val poly = ArrayList<Pair<Double, Double>>(n)
            if (n > 0) {
                val la0 = r.i32().toLong(); val lo0 = r.i32().toLong()
                poly += la0 / 1e7 to lo0 / 1e7
                var gl = 0L; var go = 0L
                for (i in 1 until n) { gl += r.svarint(); go += r.svarint(); poly += (la0 + gl * GRID_E7) / 1e7 to (lo0 + go * GRID_E7) / 1e7 }
            }
            val lines = r.varintInt(MAX_PARAMS_CHARS)
            val sb = StringBuilder()
            repeat(lines) { i ->
                if (i > 0) sb.append('\n')
                when (r.u8()) {
                    0 -> sb.append(String(r.bytes(MAX_PARAMS_CHARS * 4), Charsets.UTF_8))
                    1 -> sb.append("p=").append(b64.encodeToString(r.bytes(MAX_PARAMS_CHARS)))
                    else -> throw WireException("bad params entry")
                }
            }
            if (!r.atEnd || sb.length > MAX_PARAMS_CHARS) null else SweepPlan(id, poly, sp, br, lc, sb.toString())
        }
    } catch (e: WireException) { null } catch (e: IllegalArgumentException) { null }

    fun deflate(b: ByteArray): ByteArray {
        val d = Deflater(9, true); d.setInput(b); d.finish()
        val out = ByteArrayOutputStream(b.size / 2 + 16); val buf = ByteArray(4096)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end(); return out.toByteArray()
    }

    /** null when the data is not valid deflate or inflates beyond [MAX_INFLATED] (zip bomb). */
    fun inflate(b: ByteArray): ByteArray? {
        val i = Inflater(true); i.setInput(b)
        val out = ByteArrayOutputStream(b.size * 3); val buf = ByteArray(4096)
        return try {
            while (!i.finished()) {
                val n = i.inflate(buf)
                if (n == 0 && (i.needsInput() || i.needsDictionary())) return null
                out.write(buf, 0, n)
                if (out.size() > MAX_INFLATED) return null
            }
            out.toByteArray()
        } catch (e: java.util.zip.DataFormatException) { null } finally { i.end() }
    }

    /** The compressed bytes that travel (one event when <= [PART_BYTES], else [split]). */
    fun encode(plan: SweepPlan): ByteArray = deflate(pack(plan))
    fun decode(bytes: ByteArray): SweepPlan? = inflate(bytes)?.let { unpack(it) }

    /** What every phone ends up with, the proposer included: polygon on the wire grid. */
    fun canonical(plan: SweepPlan): SweepPlan = decode(encode(plan)) ?: plan

    fun encodedSize(plan: SweepPlan): Int = encode(plan).size
    fun fits(plan: SweepPlan): Boolean = try { encodedSize(plan) <= MAX_TOTAL_BYTES } catch (e: IllegalArgumentException) { false }

    fun split(bytes: ByteArray): List<ByteArray> = (bytes.indices step PART_BYTES).map { bytes.copyOfRange(it, minOf(bytes.size, it + PART_BYTES)) }
}
