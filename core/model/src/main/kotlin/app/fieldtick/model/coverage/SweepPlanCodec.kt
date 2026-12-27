package app.fieldtick.model.coverage

import app.fieldtick.model.terrain.TerrainInfo
import app.fieldtick.model.terrain.TerrainKind
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.roundToInt

/**
 * Compact text form of a finished [SweepPlan]: the lines themselves, so a phone that joins a group in the field needs no
 * elevation data to walk the same lines as everybody else (the group event carries the string in `SweepPlan.params`,
 * key `p=`, and a running sweep stores it, so a restart never recomputes).
 *
 * Layout (deflated, then base64url without padding): version, mode, spacing and bearing in tenths, estimated seconds, the
 * terrain source (id, label, resolution in tenths of a metre, kind), then per line the point count with its flags (closed, has
 * elevation), the track and the elevation (decimetres) as deltas from the previous line, and the points. Points are metres in the local plane around the polygon's first vertex,
 * quantised to [QUANT_M] and stored as zigzag varint deltas (the first point of a line from the end of the previous one), so a
 * 2 m step costs two bytes. A closed ring omits its repeated
 * last point.
 *
 * [encode] raises the Douglas-Peucker tolerance (none, 1, 2, 4, 8 m, never above a quarter of the spacing, so neighbouring
 * lines cannot touch) until the text fits [maxChars] and returns null when it cannot; the lines it returns
 * ([Encoded.plan]) are what [decode] produces, and the proposer must adopt those, so every phone has identical lines.
 */
object SweepPlanCodec {
    const val VERSION = 2
    const val QUANT_M = 0.5
    const val DEFAULT_MAX_CHARS = 3000
    private val TOLERANCES = doubleArrayOf(0.0, 1.0, 2.0, 4.0, 8.0)

    data class Encoded(val text: String, val plan: SweepPlan, val toleranceM: Double)

    fun encode(plan: SweepPlan, reference: GeoPoint, maxChars: Int = DEFAULT_MAX_CHARS, maxToleranceM: Double = plan.spacingM / 4.0): Encoded? {
        for (tol in TOLERANCES) {
            if (tol > maxToleranceM + 1e-9) break
            val p = if (tol == 0.0) plan else plan.copy(lines = plan.lines.map { simplify(it, reference, tol) })
            val text = write(p, reference)
            if (text.length <= maxChars) {
                val decoded = decode(text, reference) ?: return null
                return Encoded(text, decoded, tol)
            }
        }
        return null
    }

    fun decode(text: String, reference: GeoPoint): SweepPlan? = try {
        read(text, reference)
    } catch (_: Exception) {
        null // bad base64, bad deflate, truncated or nonsensical numbers
    }

    private fun simplify(l: SweepLine, ref: GeoPoint, tol: Double): SweepLine {
        if (l.points.size <= 2) return l
        val proj = LocalProjection(ref.lat, ref.lon)
        val pts = l.points.map { proj.toPoint(it) }
        val open = if (l.closed) pts.dropLast(1) else pts
        val keep = BooleanArray(open.size)
        fun dp(s: Int, e: Int) {
            if (e <= s + 1) return
            var best = -1.0
            var idx = -1
            for (i in s + 1 until e) {
                val d = segDist(open[i], open[s], open[e % open.size])
                if (d > best) { best = d; idx = i }
            }
            if (best > tol) { keep[idx] = true; dp(s, idx); dp(idx, e) }
        }
        if (l.closed) {
            if (open.size <= 3) return l
            var far = 1
            var fd = -1.0
            for (i in 1 until open.size) {
                val d = Math.hypot(open[i].x - open[0].x, open[i].y - open[0].y)
                if (d > fd) { fd = d; far = i }
            }
            keep[0] = true; keep[far] = true
            dp(0, far)
            dp(far, open.size) // wraps to vertex 0
        } else {
            keep[0] = true; keep[open.size - 1] = true
            dp(0, open.size - 1)
        }
        val kept = l.points.filterIndexed { i, _ -> i < open.size && keep[i] }
        val out = if (l.closed) {
            if (kept.size < 3) return l
            kept + kept.first()
        } else kept
        return l.copy(points = out, lengthM = Polyline.lengthM(out))
    }

    private fun segDist(p: LocalProjection.Pt, a: LocalProjection.Pt, b: LocalProjection.Pt): Double {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val l2 = dx * dx + dy * dy
        val t = if (l2 <= 1e-12) 0.0 else (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }

    private fun write(plan: SweepPlan, ref: GeoPoint): String {
        val proj = LocalProjection(ref.lat, ref.lon)
        val w = Bytes()
        w.u8(VERSION)
        w.u8(plan.mode.ordinal)
        w.varint((plan.spacingM * 10).roundToInt().toLong())
        w.varint((plan.bearingDeg * 10).roundToInt().toLong())
        w.varint(plan.estimatedSeconds.roundToInt().toLong())
        val t = plan.terrain
        if (t == null) w.u8(0) else {
            w.u8(1)
            w.str(t.sourceId); w.str(t.label)
            w.varint((t.resolutionM * 10).roundToInt().toLong())
            w.u8(t.kind.ordinal)
        }
        w.varint(plan.lines.size.toLong())
        // Everything after the first value is a delta from the previous line (they are neighbours in walking order).
        var prevTrack = 0
        var prevElev = 0L
        var px = 0L
        var py = 0L
        for (l in plan.lines) {
            val pts = if (l.closed && l.points.size > 1) l.points.dropLast(1) else l.points
            w.varint((pts.size.toLong() shl 2) or (if (l.closed) 1L else 0L) or (if (l.elevationM != null) 2L else 0L))
            w.zigzag((l.track - prevTrack).toLong())
            prevTrack = l.track
            l.elevationM?.let { val e = (it * 10).roundToInt().toLong(); w.zigzag(e - prevElev); prevElev = e }
            for (p in pts) {
                val q = proj.toPoint(p)
                val qx = Math.round(q.x / QUANT_M)
                val qy = Math.round(q.y / QUANT_M)
                w.zigzag(qx - px); w.zigzag(qy - py)
                px = qx; py = qy
            }
            if (l.closed) { val q = proj.toPoint(pts.first()); px = Math.round(q.x / QUANT_M); py = Math.round(q.y / QUANT_M) }
        }
        val deflater = Deflater(9, true)
        deflater.setInput(w.toByteArray())
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
        deflater.end()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    private fun read(text: String, ref: GeoPoint): SweepPlan? {
        val raw = Base64.getUrlDecoder().decode(text)
        val inflater = Inflater(true)
        inflater.setInput(raw)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(2048)
        while (!inflater.finished()) {
            val n = inflater.inflate(buf)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            out.write(buf, 0, n)
            if (out.size() > MAX_INFLATED) return null
        }
        inflater.end()
        val r = Reader(out.toByteArray())
        if (r.u8() != VERSION) return null
        val modes = SweepMode.entries
        val mode = modes.getOrNull(r.u8()) ?: return null
        val spacing = r.varint() / 10.0
        val bearing = r.varint() / 10.0
        val secs = r.varint().toDouble()
        val terrain = if (r.u8() == 1) {
            val id = r.str(); val label = r.str()
            val res = r.varint() / 10.0
            val kind = TerrainKind.entries.getOrNull(r.u8()) ?: return null
            TerrainInfo(id, label, res, kind, "")
        } else null
        val n = r.varint().toInt()
        if (n < 0 || n > SweepPlanner.MAX_LINES) return null
        val proj = LocalProjection(ref.lat, ref.lon)
        val lines = ArrayList<SweepLine>(n)
        var track = 0
        var elevQ = 0L
        var qx = 0L
        var qy = 0L
        for (i in 0 until n) {
            val h = r.varint()
            val closed = h and 1L != 0L
            val hasElev = h and 2L != 0L
            val m = (h ushr 2).toInt()
            track += r.zigzag().toInt()
            val elev = if (hasElev) { elevQ += r.zigzag(); elevQ / 10.0 } else null
            if (m < 1 || m > MAX_POINTS) return null
            val pts = ArrayList<GeoPoint>(m + 1)
            var fx = 0L
            var fy = 0L
            for (k in 0 until m) {
                qx += r.zigzag(); qy += r.zigzag()
                if (k == 0) { fx = qx; fy = qy }
                pts += proj.toGeo(LocalProjection.Pt(qx * QUANT_M, qy * QUANT_M))
            }
            if (closed) { pts += pts.first(); qx = fx; qy = fy }
            lines += SweepLine(i, track, pts, Polyline.lengthM(pts), closed, elev)
        }
        return SweepPlan(bearing, spacing, lines, mode, terrain, secs)
    }

    private const val MAX_INFLATED = 400_000
    private const val MAX_POINTS = 20_000

    private class Bytes {
        private val out = ByteArrayOutputStream()
        fun u8(v: Int) = out.write(v)
        fun varint(v0: Long) { var v = v0; while (v >= 0x80) { out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }; out.write(v.toInt()) }
        fun zigzag(v: Long) = varint((v shl 1) xor (v shr 63))
        fun str(s: String) { val b = s.toByteArray(Charsets.UTF_8); varint(b.size.toLong()); out.write(b) }
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private class Reader(private val b: ByteArray) {
        private var i = 0
        fun u8(): Int = if (i < b.size) b[i++].toInt() and 0xFF else throw IllegalStateException("eof")
        fun varint(): Long { var s = 0; var v = 0L; while (true) { val x = u8(); v = v or ((x and 0x7F).toLong() shl s); if (x < 0x80) return v; s += 7; if (s > 63) throw IllegalStateException() } }
        fun zigzag(): Long { val v = varint(); return (v ushr 1) xor -(v and 1) }
        fun str(): String { val n = varint().toInt(); if (n < 0 || i + n > b.size) throw IllegalStateException(); val s = String(b, i, n, Charsets.UTF_8); i += n; return s }
    }
}
