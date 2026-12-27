package app.fieldtick.group

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * Reference implementation of [GroupStore] for tests and the simulator. [dropTail] models a crash that lost the
 * unsynced tail of the event table while the (synchronous) seq reservation survived.
 */
class InMemoryGroupStore : GroupStore {
    private class Row(var env: Envelope?, val hash: ByteArray, var state: Int, val seq: Long, val type: Int, val gen: Int, val hlc: Long, val order: Long) {
        // state: 0 live, 1 compacted, 2 rejected
    }

    private val groups = LinkedHashMap<GroupId, Group>()
    private val members = HashMap<GroupId, LinkedHashMap<MemberId, Member>>()
    private val outings = LinkedHashMap<OutingId, Outing>()
    private val rows = HashMap<StreamId, java.util.TreeMap<Long, Row>>()
    private val groupOfScope = HashMap<String, GroupId>()
    private val reserved = HashMap<StreamId, Long>()
    private val compacted = HashMap<StreamId, Long>()
    private val equivocations = ArrayList<Pair<GroupId, Envelope>>()
    private val keys = HashMap<Triple<GroupId, String, Int>, ByteArray>()
    private var hlc = 0L
    private var order = 0L

    private val tracks = HashMap<Pair<OutingId, MemberId>, MutableStateFlow<List<TrackPoint>>>()
    private val findsFlow = HashMap<OutingId, MutableStateFlow<List<GroupFind>>>()
    private val coverage = HashMap<Pair<OutingId, String>, HashMap<Long, Pair<Long, MemberId>>>()
    private val sweeps = HashMap<OutingId, SweepState>()

    var seals = 0

    private val kv = HashMap<Pair<GroupId, String>, ByteArray>()
    private val blobMeta = HashMap<String, BlobInfo>()
    private val blobData = HashMap<String, ByteArray>()

    override suspend fun loadKv(g: GroupId, key: String): ByteArray? = kv[g to key]?.copyOf()
    override suspend fun saveKv(g: GroupId, key: String, value: ByteArray) { kv[g to key] = value.copyOf() }
    override suspend fun blobInfo(blobId: String): BlobInfo? = blobMeta[blobId]
    override suspend fun saveBlobInfo(info: BlobInfo) { blobMeta[info.blobId] = info }
    override suspend fun blobInfos(g: GroupId): List<BlobInfo> = blobMeta.values.filter { it.group == g }
    override suspend fun appendBlob(blobId: String, offset: Long, bytes: ByteArray): Long {
        val cur = blobData[blobId] ?: ByteArray(0)
        // Mirrors the Room store: bytes past the recorded `received` (a crash between the write and the row update) are cut
        // off when the download resumes at `received`; any other out-of-order append is refused.
        val unrecordedTail = offset == blobMeta[blobId]?.received && cur.size > offset
        require(offset == cur.size.toLong() || unrecordedTail) { "blob append at $offset, have ${cur.size}" }
        val n = cur.copyOf(offset.toInt()) + bytes; blobData[blobId] = n; return n.size.toLong()
    }
    override suspend fun readBlob(blobId: String, offset: Long, len: Int): ByteArray? {
        val b = blobData[blobId] ?: return null
        if (offset < 0 || offset > b.size) return null
        return b.copyOfRange(offset.toInt(), minOf(b.size.toLong(), offset + len).toInt())
    }
    override suspend fun dropBlobData(blobId: String) { blobData.remove(blobId) }
    fun blobBytesStored(): Long = blobData.values.sumOf { it.size.toLong() }

    override suspend fun groups(): List<Group> = groups.values.toList()
    override suspend fun saveGroup(g: Group) { groups[g.id] = g; groupOfScope[g.id.hex] = g.id }
    override suspend fun members(g: GroupId): List<Member> = members[g]?.values?.toList() ?: emptyList()
    override suspend fun upsertMember(g: GroupId, m: Member) { members.getOrPut(g) { LinkedHashMap() }[m.id] = m }
    private val seeds = HashMap<GroupId, List<Member>>()
    override suspend fun saveSeed(g: GroupId, seed: List<Member>) { seeds[g] = seed }
    override suspend fun seed(g: GroupId): List<Member> = seeds[g] ?: emptyList()
    override suspend fun outings(g: GroupId): List<Outing> = outings.values.filter { it.group == g }.sortedBy { it.startMs }
    override suspend fun saveOuting(o: Outing) { outings[o.id] = o; groupOfScope[o.id.hex] = o.group }

    override suspend fun putEnvelope(e: Envelope): PutResult {
        groupOfScope.putIfAbsent(e.scope, e.group)
        val m = rows.getOrPut(e.stream) { java.util.TreeMap() }
        val cur = m[e.seq]
        if (cur != null) return if (cur.hash.contentEquals(e.hash)) PutResult.Duplicate else PutResult.Conflict
        m[e.seq] = Row(e, e.hash, 0, e.seq, e.type, e.gen, e.hlcMs, order++)
        return PutResult.Inserted
    }

    override suspend fun nextSeq(stream: StreamId): Long = reserveSeqBlock(stream, 1)
    override suspend fun seqReserved(stream: StreamId): Long = reserved[stream] ?: 0L
    override suspend fun reserveSeqBlock(stream: StreamId, count: Int, atLeast: Long): Long {
        val v = maxOf((reserved[stream] ?: 0L) + count, atLeast)
        reserved[stream] = v
        return v
    }

    override suspend fun versionVector(g: GroupId): VersionVector {
        val vv = VersionVector()
        for ((s, m) in rows) if (groupOfScope[s.scope] == g) for (seq in m.keys) vv.add(s, seq)
        return vv
    }

    override suspend fun envelopes(stream: StreamId, from: Long, to: Long, limit: Int): List<Envelope> {
        failOn?.invoke("envelopes")
        val m = rows[stream] ?: return emptyList()
        val out = ArrayList<Envelope>()
        for ((_, r) in m.subMap(from, true, to, true)) { if (r.state == 0) { out += r.env!!; if (out.size >= limit) break } }
        return out
    }

    override suspend fun streams(g: GroupId): List<StreamId> =
        rows.keys.filter { groupOfScope[it.scope] == g }.distinct().sortedWith(compareBy({ it.scope }, { it.member.hex }))

    override suspend fun envelopesByType(scope: String, types: Set<Int>): List<Envelope> =
        rows.entries.filter { it.key.scope == scope }.sortedBy { it.key.member.hex }
            .flatMap { (_, m) -> m.values.filter { it.state == 0 && it.type in types }.map { it.env!! } }

    override suspend fun countLive(scope: String, member: MemberId, type: Int): Int = rows[StreamId(scope, member)]?.values?.count { it.state == 0 && it.type == type } ?: 0

    override suspend fun markCompacted(stream: StreamId, below: Long) {
        rows[stream]?.values?.forEach { if (it.state == 0 && it.type == EventType.FIX && it.seq < below) { it.state = 1; it.env = null } }
        compacted[stream] = maxOf(compacted[stream] ?: 0L, below - 1)
    }
    override suspend fun compactedBelow(stream: StreamId): Long = compacted[stream] ?: 0L

    override suspend fun dropCompacted(stream: StreamId, upTo: Long): Int {
        val m = rows[stream] ?: return 0
        val gone = m.headMap(upTo, true).filterValues { it.state == 1 }.keys
        gone.forEach { m.remove(it) }
        return gone.size
    }

    /** Crash injection: called with the method name at the start of [envelopes] (a test throws from it to stop the engine mid-way). */
    @Volatile var failOn: ((String) -> Unit)? = null

    override suspend fun putRejected(e: Envelope) {
        groupOfScope.putIfAbsent(e.scope, e.group)
        val m = rows.getOrPut(e.stream) { java.util.TreeMap() }
        val cur = m[e.seq]
        // Mirrors the Room store: new rejected rows only below Limits.MAX_REJECTED_PER_STREAM per stream.
        if (cur == null) { if (m.values.count { it.state == 2 } < Limits.MAX_REJECTED_PER_STREAM) m[e.seq] = Row(null, e.hash, 2, e.seq, e.type, e.gen, e.hlcMs, order++) }
        else if (cur.hash.contentEquals(e.hash)) { cur.state = 2; cur.env = null }
    }

    override suspend fun purgeAbove(stream: StreamId, cutoff: Long): Int {
        var n = 0
        rows[stream]?.tailMap(cutoff, false)?.values?.forEach { if (it.state == 0 || it.state == 1) { it.state = 2; it.env = null; n++ } }
        return n
    }


    override suspend fun recordEquivocation(e: Envelope) {
        // Mirrors the Room store: the first conflicting envelope per (scope, writer, seq) is the evidence; later variants are not kept.
        // and, like Room, at most 8 evidence rows per stream (a member equivocating on every seq must not grow the table without bound)
        if (equivocations.none { (_, x) -> x.scope == e.scope && x.writer == e.writer && x.seq == e.seq } &&
            equivocations.count { (_, x) -> x.scope == e.scope && x.writer == e.writer } < 8) equivocations += e.group to e
    }
    override suspend fun equivocations(g: GroupId): List<Envelope> = equivocations.filter { it.first == g }.map { it.second }

    override suspend fun saveKey(g: GroupId, scope: String, gen: Int, key: ByteArray) { keys[Triple(g, scope, gen)] = key.copyOf() }
    override suspend fun loadKey(g: GroupId, scope: String, gen: Int): ByteArray? = keys[Triple(g, scope, gen)]?.copyOf()
    override suspend fun keyGens(g: GroupId, scope: String): List<Int> = keys.keys.filter { it.first == g && it.second == scope }.map { it.third }.sorted()
    override suspend fun deleteKeys(g: GroupId, scope: String) { keys.keys.removeAll { it.first == g && it.second == scope } }

    override suspend fun loadHlc(): Long = hlc
    override suspend fun saveHlc(value: Long) { hlc = maxOf(hlc, value) }

    private fun trackFlow(o: OutingId, m: MemberId) = tracks.getOrPut(o to m) { MutableStateFlow(emptyList()) }
    override suspend fun putTrackPoints(o: OutingId, points: List<TrackPoint>) {
        for ((m, pts) in points.groupBy { it.member }) {
            val f = trackFlow(o, m)
            val merged = (f.value.associateBy { it.seq } + pts.associateBy { it.seq }).values.sortedBy { it.seq }
            f.value = merged
        }
    }
    /** How often the engine read a whole track (the UI path must read incrementally). */
    @Volatile var trackReads = 0
    override suspend fun trackPoints(o: OutingId, m: MemberId): List<TrackPoint> { trackReads++; return trackFlow(o, m).value }
    override suspend fun deleteTrackPoints(o: OutingId, m: MemberId?) {
        tracks.filterKeys { it.first == o && (m == null || it.second == m) }.values.forEach { it.value = emptyList() }
    }
    @Synchronized override fun observeTrack(o: OutingId, m: MemberId): Flow<List<TrackPoint>> = trackFlow(o, m)

    private fun findFlow(o: OutingId) = findsFlow.getOrPut(o) { MutableStateFlow(emptyList()) }
    override suspend fun upsertFind(f: GroupFind) {
        val fl = findFlow(f.outing)
        val old = fl.value.firstOrNull { it.findUuid == f.findUuid }
        val keep = f.copy(savedFindId = f.savedFindId ?: old?.savedFindId)
        fl.value = (fl.value.filter { it.findUuid != f.findUuid } + keep).sortedBy { it.findUuid }
    }
    override suspend fun finds(o: OutingId): List<GroupFind> = findFlow(o).value
    override suspend fun deleteFinds(o: OutingId, m: MemberId?) { findFlow(o).let { f -> f.value = f.value.filter { m != null && it.member != m } } }
    override suspend fun setSavedFind(findUuid: String, localFindId: Long?) {
        for (f in findsFlow.values) f.value = f.value.map { if (it.findUuid == findUuid) it.copy(savedFindId = localFindId) else it }
    }
    @Synchronized override fun observeFinds(o: OutingId): Flow<List<GroupFind>> = findFlow(o).map { l -> l.filter { !it.deleted } }

    override suspend fun addCoverage(o: OutingId, gridId: String, cells: LongArray, m: MemberId, firstMs: Long) {
        val map = coverage.getOrPut(o to gridId) { HashMap() }
        for (c in cells) {
            val cur = map[c]
            if (cur == null || firstMs < cur.first || (firstMs == cur.first && m.hex < cur.second.hex)) map[c] = firstMs to m
        }
    }
    override suspend fun coverage(o: OutingId, gridId: String): Map<Long, MemberId> = coverage[o to gridId]?.mapValues { it.value.second } ?: emptyMap()
    override suspend fun deleteCoverage(o: OutingId, m: MemberId?) {
        for ((k, map) in coverage) if (k.first == o) { if (m == null) map.clear() else map.entries.removeAll { it.value.second == m } }
    }
    override suspend fun saveSweep(o: OutingId, s: SweepState?) { if (s == null) sweeps.remove(o) else sweeps[o] = s }
    override suspend fun sweep(o: OutingId): SweepState? = sweeps[o]

    override suspend fun deleteGroup(g: GroupId) {
        val scopes = groupOfScope.filterValues { it == g }.keys
        groups.remove(g); members.remove(g); seeds.remove(g)
        val outs = outings.values.filter { it.group == g }.map { it.id }; outs.forEach { outings.remove(it) }
        rows.keys.removeAll { it.scope in scopes } // `reserved` stays: a rejoin with the same keys must not restart seqs (GCM nonces)
        compacted.keys.removeAll { it.scope in scopes }
        equivocations.removeAll { it.first == g }; keys.keys.removeAll { it.first == g }
        kv.keys.removeAll { it.first == g }; blobMeta.values.filter { it.group == g }.forEach { blobMeta.remove(it.blobId); blobData.remove(it.blobId) }
        for (o in outs) { tracks.keys.removeAll { it.first == o }; findsFlow.remove(o); coverage.keys.removeAll { it.first == o }; sweeps.remove(o) }
        groupOfScope.keys.removeAll(scopes)
    }

    override suspend fun wipeAll() {
        groups.clear(); members.clear(); seeds.clear(); outings.clear(); rows.clear(); groupOfScope.clear(); reserved.clear(); compacted.clear()
        equivocations.clear(); keys.clear(); kv.clear(); blobMeta.clear(); blobData.clear(); hlc = 0; tracks.clear(); findsFlow.clear(); coverage.clear(); sweeps.clear()
    }

    // ---- test helpers ----
    /** Crash that loses the last [n] inserted events (never the seq reservation). Projections are rebuilt by the engine. */
    @Synchronized fun dropTail(n: Int) {
        val all = rows.flatMap { (s, m) -> m.values.filter { it.state == 0 }.map { Triple(s, it.seq, it.order) } }.sortedByDescending { it.third }
        for ((s, seq, _) in all.take(n)) rows[s]?.remove(seq)
        // projections live in the same database file, so they roll back with the events
        if (n > 0) { tracks.values.forEach { it.value = emptyList() }; findsFlow.values.forEach { it.value = emptyList() }; coverage.clear(); sweeps.clear() }
    }

    /** Crash between the event insert and the projection write: events stay, every projection is gone. */
    @Synchronized fun dropProjections() { tracks.values.forEach { it.value = emptyList() }; findsFlow.values.forEach { it.value = emptyList() }; coverage.clear(); sweeps.clear() }

    /** Disaster model: the seq reservations are lost too (not what synchronous=FULL promises). */
    @Synchronized fun dropReservations() { reserved.clear() }

    @Synchronized fun eventCount(): Int = rows.values.sumOf { m -> m.values.count { it.state == 0 } }
    @Synchronized fun allLive(): List<Envelope> = rows.values.flatMap { m -> m.values.filter { it.state == 0 }.map { it.env!! } }
    @Synchronized fun liveSeqs(stream: StreamId): List<Long> = rows[stream]?.values?.filter { it.state == 0 }?.map { it.seq } ?: emptyList()
}
