package app.fieldtick.data.group

import androidx.room.withTransaction
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.GroupCoverageRow
import app.fieldtick.data.db.GroupDao
import app.fieldtick.data.db.GroupEquivocationRow
import app.fieldtick.data.db.GroupEventRow
import app.fieldtick.data.db.GroupBlobRow
import app.fieldtick.data.db.GroupFindRow
import app.fieldtick.data.db.GroupKvRow
import app.fieldtick.data.db.GroupMemberRow
import app.fieldtick.data.db.GroupOutingRow
import app.fieldtick.data.db.GroupRow
import app.fieldtick.data.db.GroupSeedRow
import app.fieldtick.data.db.GroupSweepRow
import app.fieldtick.data.db.GroupTrackPointRow
import app.fieldtick.group.BlobInfo
import app.fieldtick.group.Envelope
import app.fieldtick.group.EventType
import app.fieldtick.group.Group
import app.fieldtick.group.GroupFind
import app.fieldtick.group.GroupId
import app.fieldtick.group.GroupStore
import app.fieldtick.group.Limits
import app.fieldtick.group.Hex
import app.fieldtick.group.Member
import app.fieldtick.group.MemberId
import app.fieldtick.group.MemberState
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingState
import app.fieldtick.group.PhotoBlob
import app.fieldtick.group.PutResult
import app.fieldtick.group.Role
import app.fieldtick.group.StreamId
import app.fieldtick.group.SweepPlan
import app.fieldtick.group.SweepState
import app.fieldtick.group.TrackPoint
import app.fieldtick.group.VersionVector
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Room implementation of [GroupStore]. State lives in the `group_*` tables ([GroupDao]); the symmetric keys in
 * [keyStore] (never in the database). The database runs with `synchronous=FULL` (see [FieldTickDatabase.build]):
 * the seq reservation is what keeps a crashed writer from reusing a sequence number and therefore a GCM nonce.
 *
 * The version vector is derived from the `group_events` rows (live, compacted, rejected), reading only key columns.
 * Envelope payloads (<= 32 kB each) are read in pages so a result never exceeds the 2 MiB cursor window. Groups and
 * members come back in a stable order (creation time / member id), not insertion order.
 */
class RoomGroupStore(
    private val db: FieldTickDatabase,
    private val keyStore: GroupKeyFiles,
    /** `noBackupFilesDir/group-blobs`; removed by [wipeAll] and per group by [deleteGroup]. */
    private val blobsDir: File? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : GroupStore {
    private val dao: GroupDao get() = db.groupDao()

    @Volatile private var orphansSwept = false

    /** Rejected rows per stream (the cap check of [putRejected]); filled from one COUNT, then kept up to date. */
    private val rejectedCounts = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, Int>()

    override suspend fun groups(): List<Group> {
        if (!orphansSwept) {
            orphansSwept = true
            runCatching { sweepOrphanFiles() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
        return dao.groups().map {
        Group(GroupId(it.groupId), it.name, MemberId(it.meId), MemberId(it.organizerId), it.controlGen, it.createdAtMs, it.dissolved)
        }
    }

    /**
     * Removes the key and blob directories of groups the database no longer has: [deleteGroup] commits the rows first and deletes
     * the files right after, so a crash in between would leave friends' photos and the group's keys on disk for good. Runs once per
     * store, on the first [groups] (the engine's load). The directories are listed before the group rows are read: a group's row is
     * always written before its first file, so a directory listed here without a row is not one being created. A blob file whose
     * id still has a row (under another group, a move [saveBlobInfo] did not finish) stays: [rowFile] puts it in place.
     */
    internal suspend fun sweepOrphanFiles() = withContext(io) {
        val keyDirs = keyStore.dir.listFiles().orEmpty().filter { it.isDirectory && HEX_ID.matches(it.name) }
        val blobDirs = blobsDir?.listFiles().orEmpty().filter { it.isDirectory && HEX_ID.matches(it.name) }
        if (keyDirs.isEmpty() && blobDirs.isEmpty()) return@withContext
        val live = dao.groupIds().toSet()
        for (d in keyDirs) if (d.name !in live) keyStore.deleteGroup(d.name)
        for (d in blobDirs) if (d.name !in live) {
            for (f in d.listFiles().orEmpty()) if (!(BLOB_ID.matches(f.name) && dao.hasBlob(f.name))) f.deleteRecursively()
            d.delete() // only when empty
        }
    }

    override suspend fun saveGroup(g: Group) = dao.putGroup(
        GroupRow(g.id.hex, g.name, g.me.hex, g.organizer.hex, g.controlGen, g.createdAtMs, g.dissolved, g.createdAtMs),
    )

    private fun member(
        id: String, signPub: ByteArray, agreePub: ByteArray, name: String, colour: Int, role: Int, state: Int, off: Long, heard: Long?,
    ) = Member(
        MemberId(id), signPub, agreePub, name, colour,
        Role.entries.getOrElse(role) { Role.MEMBER }, MemberState.entries.getOrElse(state) { MemberState.ACTIVE }, off, heard,
    )

    override suspend fun members(g: GroupId): List<Member> = dao.members(g.hex).map {
        member(it.memberId, it.signPub, it.agreePub, it.name, it.colourArgb, it.role, it.state, it.clockOffsetMs, it.lastHeardMs)
    }

    override suspend fun upsertMember(g: GroupId, m: Member) = db.withTransaction {
        dao.putMember(
            GroupMemberRow(
                g.hex, m.id.hex, m.signPub, m.agreePub, m.name, m.colourArgb, m.role.ordinal, m.state.ordinal,
                joinedAtMs = dao.joinedAt(g.hex, m.id.hex) ?: 0, revokedCutoffJson = null,
                clockOffsetMs = m.clockOffsetMs, lastHeardMs = m.lastHeardMs,
            ),
        )
    }

    override suspend fun saveSeed(g: GroupId, seed: List<Member>) = db.withTransaction {
        dao.deleteSeed(g.hex)
        dao.putSeed(seed.mapIndexed { i, it -> GroupSeedRow(g.hex, i, it.id.hex, it.signPub, it.agreePub, it.name, it.colourArgb, it.role.ordinal, it.state.ordinal) })
    }

    override suspend fun seed(g: GroupId): List<Member> = dao.seed(g.hex).map {
        member(it.memberId, it.signPub, it.agreePub, it.name, it.colourArgb, it.role, it.state, 0, null)
    }

    override suspend fun outings(g: GroupId): List<Outing> = dao.outings(g.hex).map {
        Outing(
            OutingId(it.outingId), GroupId(it.groupId), it.name, it.startMs, it.endMs, MemberId(it.startedBy), it.gen,
            OutingState.entries.getOrElse(it.state) { OutingState.ENDED }, it.mySessionUuid, it.participating,
        )
    }

    override suspend fun saveOuting(o: Outing) = dao.putOuting(
        GroupOutingRow(o.id.hex, o.group.hex, o.name, o.startMs, o.endMs, o.startedBy.hex, o.gen, o.state.ordinal, o.mySessionUuid, o.participating),
    )

    // ---------------------------------------------------------------- events

    override suspend fun putEnvelope(e: Envelope): PutResult {
        if (dao.insertEvent(row(e, 0, e.bytes)) != -1L) return PutResult.Inserted
        val existing = dao.eventHash(e.scope, e.writer.hex, e.seq)
        return if (existing != null && existing.contentEquals(e.hash)) PutResult.Duplicate else PutResult.Conflict
    }

    private fun row(e: Envelope, compacted: Int, bytes: ByteArray?) =
        GroupEventRow(e.group.hex, e.scope, e.writer.hex, e.seq, e.gen, e.type, e.hlcMs, e.kind, bytes, e.hash, compacted)

    private fun envelope(r: GroupEventRow) =
        Envelope(GroupId(r.groupId), r.scope, r.gen, MemberId(r.memberId), r.seq, r.type, r.hlcMs, r.bytes!!, r.kind)

    override suspend fun nextSeq(stream: StreamId): Long = reserveSeqBlock(stream, 1)

    override suspend fun seqReserved(stream: StreamId): Long = dao.reserved(stream.scope, stream.member.hex) ?: 0L

    override suspend fun reserveSeqBlock(stream: StreamId, count: Int, atLeast: Long): Long = db.withTransaction {
        val s = stream.scope; val m = stream.member.hex
        dao.ensureSeq(s, m)
        dao.reserve(s, m, count, atLeast)
        dao.reserved(s, m) ?: 0L
    }

    override suspend fun versionVector(g: GroupId): VersionVector = withContext(io) {
        val vv = VersionVector()
        // Key columns only, in index order; consecutive seqs are folded into one range while streaming.
        db.query(
            "SELECT scope, memberId, seq FROM group_events WHERE groupId = ? ORDER BY scope, memberId, seq", arrayOf<Any?>(g.hex),
        ).use { c ->
            var scope = ""; var member = ""; var start = 0L; var end = -1L
            fun flush() { if (end >= start && member.isNotEmpty()) vv.addRange(StreamId(scope, MemberId(member)), start, end) }
            while (c.moveToNext()) {
                val sc = c.getString(0); val mb = c.getString(1); val seq = c.getLong(2)
                if (sc == scope && mb == member && seq == end + 1) end = seq
                else { flush(); scope = sc; member = mb; start = seq; end = seq }
            }
            flush()
        }
        vv
    }

    override suspend fun envelopes(stream: StreamId, from: Long, to: Long, limit: Int): List<Envelope> {
        val out = ArrayList<Envelope>()
        var next = from
        while (out.size < limit && next <= to) {
            val want = minOf(PAGE, limit - out.size)
            val page = dao.liveEvents(stream.scope, stream.member.hex, next, to, want)
            if (page.isEmpty()) break
            page.mapTo(out) { envelope(it) }
            next = page.last().seq + 1
            if (page.size < want) break
        }
        return out
    }

    override suspend fun streams(g: GroupId): List<StreamId> =
        dao.eventStreams(g.hex).sortedWith(compareBy({ it.scope }, { it.memberId }))
            .map { StreamId(it.scope, MemberId(it.memberId)) }

    override suspend fun envelopesByType(scope: String, types: Set<Int>): List<Envelope> {
        if (types.isEmpty()) return emptyList()
        val out = ArrayList<Envelope>()
        for (writer in dao.writersOfScope(scope)) {
            var after = 0L
            while (true) {
                val page = dao.liveEventsByType(scope, writer, types.toList(), after, PAGE)
                page.mapTo(out) { envelope(it) }
                if (page.size < PAGE) break
                after = page.last().seq
            }
        }
        return out
    }

    override suspend fun countLive(scope: String, member: MemberId, type: Int): Int = dao.countLive(scope, member.hex, type)

    override suspend fun markCompacted(stream: StreamId, below: Long) = db.withTransaction {
        val s = stream.scope; val m = stream.member.hex
        dao.compactFixes(s, m, below, EventType.FIX)
        dao.ensureSeq(s, m)
        dao.raiseCompactedBelow(s, m, below - 1)
    }

    override suspend fun compactedBelow(stream: StreamId): Long = dao.compactedBelow(stream.scope, stream.member.hex) ?: 0L

    override suspend fun dropCompacted(stream: StreamId, upTo: Long): Int = dao.dropCompacted(stream.scope, stream.member.hex, upTo)

    override suspend fun putRejected(e: Envelope) {
        val key = e.scope to e.writer.hex
        // The count is cached: counting the stream's rejected rows on every call scans the whole stream (tens of thousands of rows
        // at the caps), which made a member who sends thousands of refused envelopes cost seconds of database time.
        val counted = db.withTransaction {
            // A live row of the same envelope turns rejected whatever the count; a new row only while the stream is below the cap.
            if (dao.eventHash(e.scope, e.writer.hex, e.seq) != null) {
                dao.rejectEvent(e.scope, e.writer.hex, e.seq, e.hash); null
            } else {
                val n = rejectedCounts[key] ?: dao.countRejected(e.scope, e.writer.hex)
                if (n < Limits.MAX_REJECTED_PER_STREAM && dao.insertEvent(row(e, 2, null)) != -1L) n + 1 else n
            }
        }
        if (counted == null) rejectedCounts.remove(key) else rejectedCounts[key] = counted
    }

    override suspend fun purgeAbove(stream: StreamId, cutoff: Long): Int =
        dao.purgeAbove(stream.scope, stream.member.hex, cutoff).also { rejectedCounts.remove(stream.scope to stream.member.hex) }

    /**
     * Keeps the first conflicting envelope per (stream, seq) as evidence (section 7): a member who signs ever new variants of one
     * seq must not grow this table (each up to 32 kB) without limit. Nor one who equivocates on every seq: at most
     * [MAX_EVIDENCE_PER_STREAM] rows per stream are kept, the earliest ones (one is proof enough; the engine marks the member an
     * equivocator in memory whatever is stored, and never reads the rows back).
     */
    override suspend fun recordEquivocation(e: Envelope) {
        db.withTransaction {
            if (dao.hasEquivocation(e.scope, e.writer.hex, e.seq) == 0 && dao.equivocationCount(e.scope, e.writer.hex) < MAX_EVIDENCE_PER_STREAM) {
                dao.putEquivocation(GroupEquivocationRow(e.group.hex, e.scope, e.writer.hex, e.seq, e.hash, e.gen, e.type, e.hlcMs, e.kind, e.bytes))
            }
        }
    }

    override suspend fun equivocations(g: GroupId): List<Envelope> = dao.equivocations(g.hex).map {
        Envelope(GroupId(it.groupId), it.scope, it.gen, MemberId(it.memberId), it.seq, it.type, it.hlcMs, it.bytes, it.kind)
    }

    // ------------------------------------------------------------------ keys

    override suspend fun saveKey(g: GroupId, scope: String, gen: Int, key: ByteArray) = withContext(io) { keyStore.save(g.hex, scope, gen, key) }
    override suspend fun loadKey(g: GroupId, scope: String, gen: Int): ByteArray? = withContext(io) { keyStore.load(g.hex, scope, gen) }
    override suspend fun keyGens(g: GroupId, scope: String): List<Int> = withContext(io) { keyStore.gens(g.hex, scope) }
    override suspend fun deleteKeys(g: GroupId, scope: String) = withContext(io) { keyStore.deleteScope(g.hex, scope) }

    override suspend fun loadHlc(): Long = dao.hlc() ?: 0L

    override suspend fun saveHlc(value: Long) {
        db.withTransaction { dao.ensureMeta(); dao.raiseHlc(value) }
    }

    // ----------------------------------------------------------- projections

    override suspend fun putTrackPoints(o: OutingId, points: List<TrackPoint>) {
        if (points.isEmpty()) return
        dao.putTrackPoints(points.map { GroupTrackPointRow(o.hex, it.member.hex, it.seq, it.tMs, it.latE7, it.lonE7, it.accDm, it.doseNSvH, it.cps) })
    }

    override suspend fun trackPoints(o: OutingId, m: MemberId): List<TrackPoint> = dao.trackPoints(o.hex, m.hex).map(::point)
    override suspend fun deleteTrackPoints(o: OutingId, m: MemberId?) { if (m == null) dao.deleteTrack(o.hex) else dao.deleteTrack(o.hex, m.hex) }
    override fun observeTrack(o: OutingId, m: MemberId): Flow<List<TrackPoint>> = dao.observeTrack(o.hex, m.hex).map { l -> l.map(::point) }

    /** One statement (the interface default reads, deletes and re-inserts the whole track outside a transaction). */
    override suspend fun deleteTrackPointRange(o: OutingId, m: MemberId, from: Long, to: Long) = dao.deleteTrackRange(o.hex, m.hex, from, to)

    private fun point(r: GroupTrackPointRow) = TrackPoint(MemberId(r.memberId), r.seq, r.tMs, r.latE7, r.lonE7, r.accDm, r.doseNSvH, r.cps)

    override suspend fun upsertFind(f: GroupFind) {
        db.withTransaction {
            val saved = f.savedFindId ?: dao.savedFindOf(f.findUuid)
            dao.putFind(
                GroupFindRow(
                    f.findUuid, f.outing.hex, f.member.hex, f.tMs, f.latE7, f.lonE7, f.accDm, f.name, f.note, f.peakDoseNSvH, f.peakCps,
                    f.ratioMilli, f.band, findExtrasToJson(f.photoBlobs, f.publishable), f.deleted, saved,
                ),
            )
        }
    }

    override suspend fun finds(o: OutingId): List<GroupFind> = dao.finds(o.hex).map(::find)
    override suspend fun deleteFinds(o: OutingId, m: MemberId?) { if (m == null) dao.deleteFinds(o.hex) else dao.deleteFinds(o.hex, m.hex) }
    override suspend fun setSavedFind(findUuid: String, localFindId: Long?) = dao.setSavedFind(findUuid, localFindId)
    override fun observeFinds(o: OutingId): Flow<List<GroupFind>> = dao.observeFinds(o.hex).map { l -> l.map(::find) }

    private fun find(r: GroupFindRow): GroupFind {
        val (photos, publishable) = findExtrasFromJson(r.photoBlobsJson)
        return GroupFind(
            r.findUuid, OutingId(r.outingId), MemberId(r.memberId), r.tMs, r.latE7, r.lonE7, r.accDm, r.name, r.note,
            r.peakDoseNSvH, r.peakCps, r.ratioMilli, r.band, photos, r.deleted, r.savedFindId, publishable,
        )
    }

    override suspend fun addCoverage(o: OutingId, gridId: String, cells: LongArray, m: MemberId, firstMs: Long) {
        if (cells.isEmpty()) return
        for (chunk in cells.asList().chunked(500)) {
            db.withTransaction {
                dao.insertCoverage(chunk.map { GroupCoverageRow(o.hex, gridId, it, m.hex, firstMs) })
                for (c in chunk) dao.improveCoverage(o.hex, gridId, c, m.hex, firstMs)
            }
        }
    }

    override suspend fun coverage(o: OutingId, gridId: String): Map<Long, MemberId> =
        dao.coverage(o.hex, gridId).associate { it.cell to MemberId(it.memberId) }

    override suspend fun deleteCoverage(o: OutingId, m: MemberId?) { if (m == null) dao.deleteCoverage(o.hex) else dao.deleteCoverage(o.hex, m.hex) }

    override suspend fun saveSweep(o: OutingId, s: SweepState?) {
        db.withTransaction {
            dao.deleteSweep(o.hex)
            if (s != null) dao.putSweep(GroupSweepRow(o.hex, s.plan.planId, planToJson(s.plan), claimsToJson(s.claims), s.planHlcMs, s.planWriter.hex))
        }
    }

    override suspend fun sweep(o: OutingId): SweepState? = dao.sweep(o.hex)?.let {
        SweepState(o, planFromJson(it.planJson), it.hlcMs, MemberId(it.writer), claimsFromJson(it.claimsJson))
    }

    // --------------------------------------------------------------- kv and blobs

    override suspend fun loadKv(g: GroupId, key: String): ByteArray? = dao.kv(g.hex, key)
    override suspend fun saveKv(g: GroupId, key: String, value: ByteArray) = dao.putKv(GroupKvRow(g.hex, key, value))

    private fun blobInfo(r: GroupBlobRow) = BlobInfo(
        r.blobId, GroupId(r.groupId), OutingId(r.outingId), r.size, r.sha256, r.received, r.state == BLOB_COMPLETE, r.own, r.state == BLOB_EVICTED, r.lastUsedMs, r.kind,
    )

    override suspend fun blobInfo(blobId: String): BlobInfo? = dao.blob(blobId)?.let(::blobInfo)
    override suspend fun blobInfos(g: GroupId): List<BlobInfo> = dao.blobs(g.hex).map(::blobInfo)

    override suspend fun saveBlobInfo(info: BlobInfo) {
        require(BLOB_ID.matches(info.blobId)) { "bad blob id" }
        val before = dao.blob(info.blobId)
        if (before != null && before.groupId != info.group.hex && blobsDir != null) withContext(io) {
            // One row and one file per blob id (a content hash). When the same photo is registered for another group (shared
            // there too), the row moves, so the bytes must move with it: the file path follows the row's group.
            val from = blobFile(before.groupId, info.blobId)
            val to = blobFile(info.group.hex, info.blobId)
            if (from.exists()) {
                to.parentFile?.mkdirs()
                to.delete()
                if (!from.renameTo(to)) { from.copyTo(to, overwrite = true); from.delete() }
            }
        }
        dao.putBlob(
            GroupBlobRow(
                info.blobId, info.group.hex, info.outing.hex, info.size, info.sha256,
                if (info.complete) BLOB_COMPLETE else if (info.evicted) BLOB_EVICTED else BLOB_PARTIAL, null, info.received, info.own, info.lastUsedMs, info.kind,
            ),
        )
    }

    private fun blobFile(group: String, blobId: String): File {
        require(BLOB_ID.matches(blobId)) { "bad blob id" }
        return File(File(requireNotNull(blobsDir) { "no blob directory" }, group), blobId)
    }

    /**
     * The blob's file under the row's group. A move interrupted between [saveBlobInfo]'s rename and its row update leaves the file
     * under the previous group: it is found there and put back in place. Blocking (call on [io]).
     */
    private fun rowFile(row: GroupBlobRow): File {
        val f = blobFile(row.groupId, row.blobId)
        if (f.exists()) return f
        val stray = blobsDir?.listFiles()?.asSequence()?.filter { it.isDirectory && it.name != row.groupId }
            ?.map { File(it, row.blobId) }?.firstOrNull { it.isFile } ?: return f
        f.parentFile?.mkdirs()
        if (!stray.renameTo(f)) return stray
        return f
    }

    /**
     * The row's `received` is the resume point. Bytes past it are from a chunk whose row update was lost (process killed between
     * this write and `saveBlobInfo`): they are cut off and the chunk is written again, otherwise the download could never resume.
     * The chunk is synced before returning, so a recorded `received` never points past the bytes on disk after a power cut.
     */
    override suspend fun appendBlob(blobId: String, offset: Long, bytes: ByteArray): Long {
        val row = dao.blob(blobId) ?: throw IllegalStateException("blob not registered")
        return withContext(io) {
            val f = rowFile(row)
            f.parentFile?.mkdirs()
            val have = if (f.exists()) f.length() else 0L
            val unrecordedTail = offset == row.received && have > offset
            require(offset == have || unrecordedTail) { "blob append at $offset, have $have" }
            java.io.RandomAccessFile(f, "rw").use { raf ->
                if (unrecordedTail) raf.setLength(offset)
                raf.seek(offset)
                raf.write(bytes)
                raf.fd.sync()
                raf.length()
            }
        }
    }

    override suspend fun readBlob(blobId: String, offset: Long, len: Int): ByteArray? {
        val row = dao.blob(blobId) ?: return null
        return withContext(io) {
            val f = rowFile(row)
            if (!f.exists() || offset < 0 || offset > f.length()) null
            else java.io.RandomAccessFile(f, "r").use { raf ->
                raf.seek(offset)
                val n = minOf(len.toLong(), f.length() - offset).toInt()
                ByteArray(n).also { raf.readFully(it) }
            }
        }
    }

    override suspend fun dropBlobData(blobId: String) {
        val row = dao.blob(blobId) ?: return
        withContext(io) { rowFile(row).delete() }
    }

    // --------------------------------------------------------------- removal

    override suspend fun deleteGroup(g: GroupId) {
        db.withTransaction {
            val outings = dao.outingIds(g.hex)
            val scopes = HashSet<String>().apply {
                add(g.hex); addAll(outings)
                dao.eventStreams(g.hex).forEach { add(it.scope) }
            }
            val me = dao.groups().firstOrNull { it.groupId == g.hex }?.meId
            for (o in outings) { dao.deleteTrack(o); dao.deleteFinds(o); dao.deleteCoverage(o); dao.deleteSweep(o) }
            // This phone's seq reservations stay (only the compaction marker goes): the same identity can rejoin this group with the
            // same keys, and restarting at seq 1 would reuse AES-GCM nonces under the same per-writer subkey. Other members' rows
            // (compaction marks of their streams) go: they name friends' member ids and protect nothing here.
            for (s in scopes) { dao.clearCompacted(s); if (me != null) dao.deleteOthersSeq(s, me) }
            // The user's own sessions stay; only their link to the vanished outings goes.
            if (outings.isNotEmpty()) dao.unlinkSessions(outings)
            dao.deleteEvents(g.hex); dao.deleteEquivocations(g.hex); dao.deleteBlobs(g.hex); dao.deleteKv(g.hex)
            // The cells these members covered, kept by the coverage layer after the outings (unless they share another group).
            dao.deleteRemoteCoverageOfGroup(g.hex)
            dao.deleteSeed(g.hex); dao.deleteMembers(g.hex); dao.deleteOutings(g.hex); dao.deleteGroupRow(g.hex)
        }
        rejectedCounts.clear()
        withContext(io) {
            keyStore.deleteGroup(g.hex)
            blobsDir?.let { File(it, g.hex).deleteRecursively() }
        }
    }

    /** Friends' data outside the group tables ([GroupDataGuard.FRIEND_TABLES]) is on this phone. */
    suspend fun hasFriendData(): Boolean = dao.hasRemoteCoverage()

    override suspend fun wipeAll() {
        db.withTransaction {
            dao.wipeGroups(); dao.wipeMembers(); dao.wipeOutings(); dao.wipeEvents(); dao.wipeSeq()
            dao.wipeEquivocations(); dao.wipeTrack(); dao.wipeFinds(); dao.wipeCoverage(); dao.wipeSweep(); dao.wipeBlobs(); dao.wipeMeta(); dao.wipeKv()
            dao.wipeSeed(); dao.wipeRemoteCoverage()
            dao.unlinkAllSessions()
        }
        rejectedCounts.clear()
        withContext(io) {
            keyStore.deleteAll()
            blobsDir?.deleteRecursively()
        }
    }

    private companion object {
        /** 32 kB envelopes: 32 per page is about 1 MiB, well below the 2 MiB cursor window. */
        const val PAGE = 32
        /** Equivocation evidence rows kept per stream (each up to 32 kB). */
        const val MAX_EVIDENCE_PER_STREAM = 8
        const val BLOB_PARTIAL = 0
        const val BLOB_COMPLETE = 1
        const val BLOB_EVICTED = 2
        val BLOB_ID = Regex("[0-9a-f]{1,64}")
        val HEX_ID = Regex("[0-9a-f]+")

        fun blobsToJson(l: List<PhotoBlob>): String = JSONArray().apply {
            for (b in l) put(JSONObject().put("id", b.blobId).put("sha", Hex.encode(b.sha256)).put("size", b.size).apply { if (b.fullBlobId != null && b.fullSha256 != null) put("fid", b.fullBlobId).put("fsha", Hex.encode(b.fullSha256!!)).put("fsize", b.fullSize) })
        }.toString()

        /**
         * `group_finds.photoBlobsJson` also carries the find's `publishable` flag, without a schema change: a plain JSON array
         * (photos only, rows written before the flag existed) means not publishable; a publishable find is stored as
         * `{"publishable":true,"photos":[...]}`. Still here after v19 (which changed only the key of `group_finds`, as a bug fix);
         * moving it to a column of its own is a separate decision (GROUP_MODE.md 15.1).
         */
        fun findExtrasToJson(photos: List<PhotoBlob>, publishable: Boolean): String =
            if (!publishable) blobsToJson(photos) else JSONObject().put("publishable", true).put("photos", JSONArray(blobsToJson(photos))).toString()

        fun findExtrasFromJson(s: String): Pair<List<PhotoBlob>, Boolean> {
            if (!s.trimStart().startsWith("{")) return blobsFromJson(s) to false
            val o = runCatching { JSONObject(s) }.getOrNull() ?: return emptyList<PhotoBlob>() to false
            return blobsFromJson(o.optJSONArray("photos")?.toString() ?: "[]") to o.optBoolean("publishable", false)
        }

        fun blobsFromJson(s: String): List<PhotoBlob> = runCatching {
            val a = JSONArray(s)
            List(a.length()) { val o = a.getJSONObject(it); PhotoBlob(o.getString("id"), Hex.decode(o.getString("sha")), o.getInt("size"), o.optString("fid").ifEmpty { null }, if (o.has("fsha")) Hex.decode(o.getString("fsha")) else null, o.optInt("fsize", 0)) }
        }.getOrDefault(emptyList())

        fun planToJson(p: SweepPlan): String = JSONObject()
            .put("planId", p.planId)
            .put("polygon", JSONArray().apply { for ((la, lo) in p.polygon) put(JSONArray().put(la).put(lo)) })
            .put("spacingM", p.spacingM).put("bearingDeg", p.bearingDeg).put("lineCount", p.lineCount).put("params", p.params)
            .toString()

        fun planFromJson(s: String): SweepPlan {
            val o = JSONObject(s)
            val poly = o.getJSONArray("polygon")
            return SweepPlan(
                o.getString("planId"), List(poly.length()) { val p = poly.getJSONArray(it); p.getDouble(0) to p.getDouble(1) },
                o.getInt("spacingM"), o.getInt("bearingDeg"), o.getInt("lineCount"), o.optString("params", ""),
            )
        }

        fun claimsToJson(c: Map<Int, MemberId>): String = JSONObject().apply { for ((k, v) in c) put(k.toString(), v.hex) }.toString()

        fun claimsFromJson(s: String): Map<Int, MemberId> = runCatching {
            val o = JSONObject(s)
            o.keys().asSequence().associate { it.toInt() to MemberId(o.getString(it)) }
        }.getOrDefault(emptyMap())
    }
}
