package app.fieldtick.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** `(scope, memberId)` of a stream. */
data class GroupStreamKey(val scope: String, val memberId: String)

/** Event header without the payload (never drags the blob into the cursor window). */
data class GroupEventHeader(val scope: String, val memberId: String, val seq: Long)

data class GroupCoverageCell(val cell: Long, val memberId: String)

/** DAO of the group tables. The [app.fieldtick.data.group.RoomGroupStore] composes these inside transactions. */
@Dao
interface GroupDao {
    // ---- groups, members, outings ----
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putGroup(row: GroupRow)

    @Query("SELECT * FROM group_groups ORDER BY createdAtMs, groupId")
    suspend fun groups(): List<GroupRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMember(row: GroupMemberRow)

    @Query("SELECT joinedAtMs FROM group_members WHERE groupId = :g AND memberId = :m")
    suspend fun joinedAt(g: String, m: String): Long?

    @Query("SELECT * FROM group_members WHERE groupId = :g ORDER BY joinedAtMs, memberId")
    suspend fun members(g: String): List<GroupMemberRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putOuting(row: GroupOutingRow)

    @Query("SELECT * FROM group_outings WHERE groupId = :g ORDER BY startMs, outingId")
    suspend fun outings(g: String): List<GroupOutingRow>

    @Query("SELECT outingId FROM group_outings WHERE groupId = :g")
    suspend fun outingIds(g: String): List<String>

    @Query("SELECT groupId FROM group_groups WHERE groupId = :scope")
    suspend fun groupOfControlScope(scope: String): String?

    @Query("SELECT groupId FROM group_outings WHERE outingId = :scope")
    suspend fun groupOfOuting(scope: String): String?

    // ---- events ----
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEvent(row: GroupEventRow): Long

    @Query("SELECT hash FROM group_events WHERE scope = :scope AND memberId = :m AND seq = :seq")
    suspend fun eventHash(scope: String, m: String, seq: Long): ByteArray?

    @Query("UPDATE group_events SET compacted = 2, bytes = NULL WHERE scope = :scope AND memberId = :m AND seq = :seq AND hash = :hash")
    suspend fun rejectEvent(scope: String, m: String, seq: Long, hash: ByteArray): Int

    @Query("SELECT COUNT(*) FROM group_events WHERE scope = :scope AND memberId = :m AND compacted = 2")
    suspend fun countRejected(scope: String, m: String): Int

    @Query("UPDATE group_events SET compacted = 2, bytes = NULL WHERE scope = :scope AND memberId = :m AND seq > :cutoff AND compacted IN (0, 1)")
    suspend fun purgeAbove(scope: String, m: String, cutoff: Long): Int

    @Query("UPDATE group_events SET compacted = 1, bytes = NULL WHERE scope = :scope AND memberId = :m AND compacted = 0 AND type = :fixType AND seq < :below")
    suspend fun compactFixes(scope: String, m: String, below: Long, fixType: Int): Int

    /** Retention (round 2): compacted rows up to [upTo] go; the engine keeps their seqs in a durable note. */
    @Query("DELETE FROM group_events WHERE scope = :scope AND memberId = :m AND compacted = 1 AND seq <= :upTo")
    suspend fun dropCompacted(scope: String, m: String, upTo: Long): Int

    /** Live rows only, ascending; the caller pages with [limit]. */
    @Query(
        "SELECT * FROM group_events WHERE scope = :scope AND memberId = :m AND seq BETWEEN :from AND :to AND compacted = 0 " +
            "ORDER BY seq LIMIT :limit",
    )
    suspend fun liveEvents(scope: String, m: String, from: Long, to: Long, limit: Int): List<GroupEventRow>

    @Query("SELECT DISTINCT scope, memberId FROM group_events WHERE groupId = :g")
    suspend fun eventStreams(g: String): List<GroupStreamKey>

    @Query("SELECT DISTINCT memberId FROM group_events WHERE scope = :scope ORDER BY memberId")
    suspend fun writersOfScope(scope: String): List<String>

    @Query("SELECT COUNT(*) FROM group_events WHERE scope = :scope AND memberId = :m AND type = :type AND compacted = 0")
    suspend fun countLive(scope: String, m: String, type: Int): Int

    @Query("SELECT * FROM group_events WHERE scope = :scope AND memberId = :m AND type IN (:types) AND compacted = 0 AND seq > :after ORDER BY seq LIMIT :limit")
    suspend fun liveEventsByType(scope: String, m: String, types: List<Int>, after: Long, limit: Int): List<GroupEventRow>

    // ---- seq ----
    @Query("INSERT OR IGNORE INTO group_seq (scope, memberId, reserved, compactedBelow) VALUES (:scope, :m, 0, 0)")
    suspend fun ensureSeq(scope: String, m: String)

    /** The reservation itself: one atomic UPDATE (callers run it inside a transaction with [ensureSeq]). */
    @Query("UPDATE group_seq SET reserved = MAX(reserved + :count, :atLeast) WHERE scope = :scope AND memberId = :m")
    suspend fun reserve(scope: String, m: String, count: Int, atLeast: Long)

    @Query("SELECT reserved FROM group_seq WHERE scope = :scope AND memberId = :m")
    suspend fun reserved(scope: String, m: String): Long?

    @Query("UPDATE group_seq SET compactedBelow = MAX(compactedBelow, :v) WHERE scope = :scope AND memberId = :m")
    suspend fun raiseCompactedBelow(scope: String, m: String, v: Long)

    @Query("SELECT compactedBelow FROM group_seq WHERE scope = :scope AND memberId = :m")
    suspend fun compactedBelow(scope: String, m: String): Long?

    // ---- equivocations ----
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun putEquivocation(row: GroupEquivocationRow)

    @Query("SELECT COUNT(*) FROM group_equivocations WHERE scope = :scope AND memberId = :m AND seq = :seq")
    suspend fun hasEquivocation(scope: String, m: String, seq: Long): Int

    /** Evidence rows kept for one stream (primary-key prefix scan). */
    @Query("SELECT COUNT(*) FROM group_equivocations WHERE scope = :scope AND memberId = :m")
    suspend fun equivocationCount(scope: String, m: String): Int

    @Query("SELECT * FROM group_equivocations WHERE groupId = :g ORDER BY scope, memberId, seq")
    suspend fun equivocations(g: String): List<GroupEquivocationRow>

    // ---- meta ----
    @Query("INSERT OR IGNORE INTO group_meta (id, hlc) VALUES (1, 0)")
    suspend fun ensureMeta()

    @Query("UPDATE group_meta SET hlc = MAX(hlc, :v) WHERE id = 1")
    suspend fun raiseHlc(v: Long)

    @Query("SELECT hlc FROM group_meta WHERE id = 1")
    suspend fun hlc(): Long?

    // ---- projections ----
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putTrackPoints(rows: List<GroupTrackPointRow>)

    @Query("SELECT * FROM group_track_points WHERE outingId = :o AND memberId = :m ORDER BY seq")
    suspend fun trackPoints(o: String, m: String): List<GroupTrackPointRow>

    @Query("SELECT * FROM group_track_points WHERE outingId = :o AND memberId = :m ORDER BY seq")
    fun observeTrack(o: String, m: String): Flow<List<GroupTrackPointRow>>

    @Query("DELETE FROM group_track_points WHERE outingId = :o AND memberId = :m")
    suspend fun deleteTrack(o: String, m: String)

    @Query("DELETE FROM group_track_points WHERE outingId = :o")
    suspend fun deleteTrack(o: String)

    @Query("DELETE FROM group_track_points WHERE outingId = :o AND memberId = :m AND seq BETWEEN :from AND :to")
    suspend fun deleteTrackRange(o: String, m: String, from: Long, to: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putFind(row: GroupFindRow)

    /** The user's kept copy of a find (one per find uuid, whichever outing it was kept from). */
    @Query("SELECT savedFindId FROM group_finds WHERE findUuid = :uuid AND savedFindId IS NOT NULL LIMIT 1")
    suspend fun savedFindOf(uuid: String): Long?

    @Query("SELECT * FROM group_finds WHERE outingId = :o ORDER BY findUuid")
    suspend fun finds(o: String): List<GroupFindRow>

    @Query("SELECT * FROM group_finds WHERE outingId = :o AND deleted = 0 ORDER BY findUuid")
    fun observeFinds(o: String): Flow<List<GroupFindRow>>

    @Query("DELETE FROM group_finds WHERE outingId = :o AND memberId = :m")
    suspend fun deleteFinds(o: String, m: String)

    @Query("DELETE FROM group_finds WHERE outingId = :o")
    suspend fun deleteFinds(o: String)

    @Query("UPDATE group_finds SET savedFindId = :id WHERE findUuid = :uuid")
    suspend fun setSavedFind(uuid: String, id: Long?)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCoverage(rows: List<GroupCoverageRow>)

    /** Keeps the smallest (firstMs, memberId) per cell. */
    @Query(
        "UPDATE group_coverage SET firstMs = :firstMs, memberId = :m WHERE outingId = :o AND gridId = :grid AND cell = :cell " +
            "AND (firstMs > :firstMs OR (firstMs = :firstMs AND memberId > :m))",
    )
    suspend fun improveCoverage(o: String, grid: String, cell: Long, m: String, firstMs: Long): Int

    @Query("SELECT cell, memberId FROM group_coverage WHERE outingId = :o AND gridId = :grid")
    suspend fun coverage(o: String, grid: String): List<GroupCoverageCell>

    @Query("DELETE FROM group_coverage WHERE outingId = :o AND memberId = :m")
    suspend fun deleteCoverage(o: String, m: String)

    @Query("DELETE FROM group_coverage WHERE outingId = :o")
    suspend fun deleteCoverage(o: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSweep(row: GroupSweepRow)

    @Query("DELETE FROM group_sweep WHERE outingId = :o")
    suspend fun deleteSweep(o: String)

    @Query("SELECT * FROM group_sweep WHERE outingId = :o ORDER BY hlcMs DESC LIMIT 1")
    suspend fun sweep(o: String): GroupSweepRow?

    // ---- removal ----
    @Query("DELETE FROM group_events WHERE groupId = :g")
    suspend fun deleteEvents(g: String)

    @Query("DELETE FROM group_equivocations WHERE groupId = :g")
    suspend fun deleteEquivocations(g: String)

    @Query("DELETE FROM group_blobs WHERE groupId = :g")
    suspend fun deleteBlobs(g: String)

    @Query("DELETE FROM group_kv WHERE groupId = :g")
    suspend fun deleteKv(g: String)

    @Query("DELETE FROM group_kv") suspend fun wipeKv()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putKv(row: GroupKvRow)

    @Query("SELECT value FROM group_kv WHERE groupId = :g AND `key` = :key")
    suspend fun kv(g: String, key: String): ByteArray?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putBlob(row: GroupBlobRow)

    @Query("SELECT * FROM group_blobs WHERE blobId = :id")
    suspend fun blob(id: String): GroupBlobRow?

    @Query("SELECT * FROM group_blobs WHERE groupId = :g")
    suspend fun blobs(g: String): List<GroupBlobRow>

    @Query("DELETE FROM group_seq WHERE scope = :scope")
    suspend fun deleteSeq(scope: String)

    @Query("UPDATE group_seq SET compactedBelow = 0 WHERE scope = :scope")
    suspend fun clearCompacted(scope: String)

    /** Other members' rows of a scope (compaction marks of their streams); this phone's own reservations stay. */
    @Query("DELETE FROM group_seq WHERE scope = :scope AND memberId != :me")
    suspend fun deleteOthersSeq(scope: String, me: String)

    @Query("SELECT groupId FROM group_groups")
    suspend fun groupIds(): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM group_blobs WHERE blobId = :id)")
    suspend fun hasBlob(id: String): Boolean

    @Query("DELETE FROM group_members WHERE groupId = :g")
    suspend fun deleteMembers(g: String)

    @Query("DELETE FROM group_outings WHERE groupId = :g")
    suspend fun deleteOutings(g: String)

    @Query("DELETE FROM group_groups WHERE groupId = :g")
    suspend fun deleteGroupRow(g: String)

    @Query("DELETE FROM group_groups") suspend fun wipeGroups()
    @Query("DELETE FROM group_members") suspend fun wipeMembers()
    @Query("DELETE FROM group_outings") suspend fun wipeOutings()
    @Query("DELETE FROM group_events") suspend fun wipeEvents()
    @Query("DELETE FROM group_seq") suspend fun wipeSeq()
    @Query("DELETE FROM group_equivocations") suspend fun wipeEquivocations()
    @Query("DELETE FROM group_track_points") suspend fun wipeTrack()
    @Query("DELETE FROM group_finds") suspend fun wipeFinds()
    @Query("DELETE FROM group_coverage") suspend fun wipeCoverage()
    @Query("DELETE FROM group_sweep") suspend fun wipeSweep()
    @Query("DELETE FROM group_blobs") suspend fun wipeBlobs()
    @Query("DELETE FROM group_meta") suspend fun wipeMeta()
    @Query("DELETE FROM group_seed") suspend fun wipeSeed()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSeed(rows: List<GroupSeedRow>)

    @Query("SELECT * FROM group_seed WHERE groupId = :g ORDER BY position")
    suspend fun seed(g: String): List<GroupSeedRow>

    @Query("DELETE FROM group_seed WHERE groupId = :g")
    suspend fun deleteSeed(g: String)

    /** Other members' covered cells (`coverage_remote_cells`) of the members of [g] who are in no other group of this phone. */
    @Query(
        "DELETE FROM coverage_remote_cells WHERE memberHex IN (SELECT memberId FROM group_members WHERE groupId = :g) " +
            "AND memberHex NOT IN (SELECT memberId FROM group_members WHERE groupId != :g)",
    )
    suspend fun deleteRemoteCoverageOfGroup(g: String)

    @Query("DELETE FROM coverage_remote_cells") suspend fun wipeRemoteCoverage()
    @Query("SELECT EXISTS(SELECT 1 FROM coverage_remote_cells)") suspend fun hasRemoteCoverage(): Boolean

    @Query("UPDATE sessions SET groupOutingId = NULL WHERE groupOutingId IS NOT NULL")
    suspend fun unlinkAllSessions()

    @Query("UPDATE sessions SET groupOutingId = NULL WHERE groupOutingId IN (:outings)")
    suspend fun unlinkSessions(outings: List<String>)
}
