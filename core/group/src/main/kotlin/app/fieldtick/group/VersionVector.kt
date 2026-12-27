package app.fieldtick.group

/** Sorted, merged, closed ranges of sequence numbers (1-based). Immutable. */
class RangeSet private constructor(private val flat: LongArray) {
    val ranges: List<LongRange> get() = List(flat.size / 2) { flat[it * 2]..flat[it * 2 + 1] }
    val isEmpty: Boolean get() = flat.isEmpty()
    val max: Long get() = if (flat.isEmpty()) 0 else flat[flat.size - 1]
    val count: Long get() { var n = 0L; var i = 0; while (i < flat.size) { n += flat[i + 1] - flat[i] + 1; i += 2 }; return n }

    fun contains(seq: Long): Boolean {
        var lo = 0; var hi = flat.size / 2 - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                seq < flat[mid * 2] -> hi = mid - 1
                seq > flat[mid * 2 + 1] -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }

    fun add(seq: Long): RangeSet = add(seq, seq)

    fun add(from: Long, to: Long): RangeSet {
        if (to < from) return this
        val out = ArrayList<Long>(flat.size + 2)
        var f = from; var t = to; var placed = false
        var i = 0
        while (i < flat.size) {
            val a = flat[i]; val b = flat[i + 1]
            if (b < f - 1) { out += a; out += b }
            else if (a > t + 1) {
                if (!placed) { out += f; out += t; placed = true }
                out += a; out += b
            } else { f = minOf(f, a); t = maxOf(t, b) }
            i += 2
        }
        if (!placed) { out += f; out += t }
        return RangeSet(out.toLongArray())
    }

    fun union(other: RangeSet): RangeSet { var r = this; for (x in other.ranges) r = r.add(x.first, x.last); return r }

    /** Ranges of `this` that [other] lacks. */
    fun minus(other: RangeSet): List<LongRange> {
        val out = ArrayList<LongRange>()
        for (r in ranges) {
            var cur = r.first
            for (o in other.ranges) {
                if (o.last < cur) continue
                if (o.first > r.last) break
                if (o.first > cur) out += cur..(o.first - 1)
                cur = maxOf(cur, o.last + 1)
                if (cur > r.last) break
            }
            if (cur <= r.last) out += cur..r.last
        }
        return out
    }

    override fun equals(other: Any?) = other is RangeSet && flat.contentEquals(other.flat)
    override fun hashCode() = flat.contentHashCode()
    override fun toString() = ranges.joinToString(",") { "${it.first}-${it.last}" }.ifEmpty { "{}" }

    companion object {
        val EMPTY = RangeSet(LongArray(0))
        fun of(vararg r: LongRange): RangeSet { var s = EMPTY; for (x in r) s = s.add(x.first, x.last); return s }
        fun fromFlat(flat: LongArray): RangeSet { var s = EMPTY; var i = 0; while (i + 1 < flat.size) { s = s.add(flat[i], flat[i + 1]); i += 2 }; return s }
    }
}

/** Seq ranges held per stream; normally one range. Mutable, not thread safe (the engine owns it under its lock). */
class VersionVector(initial: Map<StreamId, RangeSet> = emptyMap()) {
    private val map = HashMap<StreamId, RangeSet>(initial)

    val streams: Set<StreamId> get() = map.keys
    fun ranges(stream: StreamId): RangeSet = map[stream] ?: RangeSet.EMPTY
    fun has(stream: StreamId, seq: Long): Boolean = map[stream]?.contains(seq) == true
    fun add(stream: StreamId, seq: Long) { map[stream] = ranges(stream).add(seq) }
    fun addRange(stream: StreamId, from: Long, to: Long) { map[stream] = ranges(stream).add(from, to) }
    fun maxSeq(stream: StreamId): Long = ranges(stream).max
    fun snapshot(): Map<StreamId, RangeSet> = HashMap(map)

    /** What `this` has and [other] lacks, per stream. */
    fun missingFrom(other: VersionVector): List<Pair<StreamId, LongRange>> {
        val out = ArrayList<Pair<StreamId, LongRange>>()
        for ((s, r) in map) for (x in r.minus(other.ranges(s))) out += s to x
        return out
    }

    fun copy() = VersionVector(map)
    override fun equals(other: Any?) = other is VersionVector && map.filterValues { !it.isEmpty } == other.map.filterValues { !it.isEmpty }
    override fun hashCode() = map.filterValues { !it.isEmpty }.hashCode()
    override fun toString() = map.entries.joinToString { "${it.key.scope.take(4)}/${it.key.member.hex.take(4)}=${it.value}" }
}
