package app.fieldtick.data.group

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.CoverageRepository
import app.fieldtick.data.OutingArchiveJson
import app.fieldtick.data.T0
import app.fieldtick.data.TestGraph
import app.fieldtick.data.backup.BackupSource
import app.fieldtick.data.backup.PendingRestore
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.softwareKey
import app.fieldtick.data.settings.SettingsRepository
import app.fieldtick.group.BlobInfo
import app.fieldtick.group.Envelope
import app.fieldtick.group.GroupFind
import app.fieldtick.group.Group
import app.fieldtick.group.GroupId
import app.fieldtick.group.Member
import app.fieldtick.group.MemberId
import app.fieldtick.group.MemberState
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingState
import app.fieldtick.group.Role
import app.fieldtick.group.StreamId
import app.fieldtick.group.TrackPoint
import app.fieldtick.model.board.ArchivedCoverage
import app.fieldtick.model.board.ArchivedTrack
import app.fieldtick.model.board.OutingArchive
import app.fieldtick.model.coverage.CoverageGrid
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipFile

/**
 * Independent review of the group persistence (group verification round 1, area "data"): backup content, restore leftovers,
 * crash consistency of blobs, bounded evidence, query plans on large logs and the durability pragma.
 */
@RunWith(RobolectricTestRunner::class)
class GroupPersistenceReviewTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dirs = GroupDirs(ctx)
    private val g = GroupId("1234567890abcdef1234567890abcdef")
    private val g2 = GroupId("99999999999999999999999999999999")
    private val o = OutingId("fedcba0987654321fedcba0987654321")
    private val me = MemberId("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    private val friend = MemberId("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
    private val other = MemberId("cccccccccccccccccccccccccccccccc")
    private val open = ArrayList<TestGraph>()

    @After fun tearDown() {
        open.forEach { runCatching { it.close() } }
        scope.cancel(); dirs.deleteAll()
        PendingRestore.previousDir(ctx).deleteRecursively()
    }

    private fun graph(db: FieldTickDatabase = FieldTickDatabase.inMemory(ctx)) = TestGraph(db = db).also { open += it }
    private fun store(graph: TestGraph) = RoomGroupStore(graph.db, GroupKeyFiles(dirs.keysDir, AesGcmCipher({ softwareKey() })), dirs.blobsDir)
    private fun member(id: MemberId, name: String) = Member(id, ByteArray(65) { 1 }, ByteArray(65) { 2 }, name, 0, Role.MEMBER, MemberState.ACTIVE)
    private fun settings(name: String) = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "$name.preferences_pb") })
    private fun count(d: SQLiteDatabase, sql: String) = d.rawQuery(sql, null).use { it.moveToFirst(); it.getInt(0) }

    /** A group with an outing, a friend, the friend's coverage cells kept by the coverage layer, and a friend's find the user kept. */
    private suspend fun fillWithFriendData(graph: TestGraph): RoomGroupStore {
        val s = store(graph)
        s.saveGroup(Group(g, "Friends", me, me, 0, 1))
        s.upsertMember(g, member(me, "Me")); s.upsertMember(g, member(friend, "Jana"))
        s.saveOuting(Outing(o, g, "Walk", 1, null, me, 0, OutingState.ACTIVE, null, true))
        s.putEnvelope(Envelope(g, o.hex, 0, friend, 1, 10, 5, ByteArray(60) { 3 }))
        CoverageRepository(graph.db, Dispatchers.IO).addRemoteCells(friend.hex, longArrayOf(CoverageGrid.cellOf(50.0, 14.0), CoverageGrid.cellOf(50.0, 14.0001)))
        // What GroupFindKeeper writes for "Keep" on Jana's find.
        graph.finds.create(Find(uuid = "kept-find-1", wallMs = 5, lat = 50.0, lon = 14.0, name = "Rock", originTripUuid = "group:${o.hex}", originLabel = "Walk · Jana"))
        return s
    }

    // ---------------------------------------------------------------------------------------------------- backup content

    @Test fun backupHoldsNoFriendCoverageCellsAndNoRawOutingOrMemberId() = runBlocking<Unit> {
        val graph = graph(FieldTickDatabase.build(ctx, name = "review-backup.db"))
        fillWithFriendData(graph)
        val archive = BackupSource(ctx, graph.db, settings("review1"), graph.files, Dispatchers.IO) { T0 }.createBackup()
        ZipFile(archive.file).use { z ->
            val bytes = z.entries().toList().joinToString("") { e -> z.getInputStream(e).readBytes().toString(Charsets.ISO_8859_1) }
            for (raw in listOf(g.hex, o.hex, me.hex, friend.hex)) assertWithMessage("raw id $raw in the backup").that(bytes).doesNotContain(raw)
            val copy = File(ctx.cacheDir, "review-copy.db")
            z.getInputStream(z.getEntry("database/fieldtick.db")).use { i -> copy.outputStream().use { i.copyTo(it) } }
            val d = SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY)
            try {
                assertThat(count(d, "SELECT COUNT(*) FROM coverage_remote_cells")).isEqualTo(0)
                // The kept find stays the user's own (with its "From …" badge); only the outing link is pseudonymous.
                d.rawQuery("SELECT originTripUuid, originLabel FROM finds WHERE uuid = 'kept-find-1'", null).use { c ->
                    assertThat(c.moveToFirst()).isTrue()
                    assertThat(c.getString(0)).startsWith("group:")
                    assertThat(c.getString(0)).isNotEqualTo("group:${o.hex}")
                    assertThat(c.getString(1)).isEqualTo("Walk · Jana")
                }
            } finally { d.close(); copy.delete() }
        }
        // The live database is untouched.
        assertThat(CoverageRepository(graph.db, Dispatchers.IO).remoteCellCount()).isEqualTo(2)
        assertThat(graph.finds.idForUuid("kept-find-1")).isNotNull()
    }

    // ---------------------------------------------------------------------------------------------------- restore leftovers

    @Test fun restoreOntoAPhoneInTheGroupLeavesNoGroupDataBehind() = runBlocking<Unit> {
        val live = graph(FieldTickDatabase.build(ctx))
        val prefs = settings("review2")
        val archive = BackupSource(ctx, live.db, prefs, live.files, Dispatchers.IO) { T0 }.createBackup()
        // After the backup the phone joins a group and walks with friends; then the old backup is restored.
        fillWithFriendData(live)
        val declined = File(ctx.noBackupFilesDir, "sweep_declined_proposals.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        BackupSource(ctx, live.db, prefs, live.files, Dispatchers.IO) { T0 + 3_600_000 }.stageRestore(archive.file)
        live.close(); open -= live
        assertThat(PendingRestore.confirm(ctx, T0 + 7_200_000)).isTrue()
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = live.files.photosDir, groupWiper = {}, newestLiveDataMs = { null })).isTrue()

        // The sweep plans the group proposed (declined-proposal details) go with the group.
        assertThat(declined.exists()).isFalse()
        // The previous generation kept for a manual undo holds the user's data, but no group data (the identity that could use it is gone).
        val previous = File(PendingRestore.previousDir(ctx), FieldTickDatabase.NAME)
        assertThat(previous.isFile).isTrue()
        val d = SQLiteDatabase.openDatabase(previous.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            for (t in GroupDataGuard.GROUP_TABLES) assertWithMessage("previous generation $t").that(count(d, "SELECT COUNT(*) FROM $t")).isEqualTo(0)
            assertThat(count(d, "SELECT COUNT(*) FROM coverage_remote_cells")).isEqualTo(0)
            assertThat(count(d, "SELECT COUNT(*) FROM finds WHERE uuid = 'kept-find-1'")).isEqualTo(1)
        } finally { d.close() }
    }

    // ---------------------------------------------------------------------------------------------------- leaving / deleting a group

    @Test fun deletingAGroupRemovesItsMembersCoverageCellsButKeepsThoseOfAnotherGroup() = runBlocking<Unit> {
        val graph = graph()
        val s = fillWithFriendData(graph)
        val coverage = CoverageRepository(graph.db, Dispatchers.IO)
        // "other" is in both groups: their cells stay while the second group exists.
        s.saveGroup(Group(g2, "Club", me, me, 0, 2))
        s.upsertMember(g, member(other, "Petr")); s.upsertMember(g2, member(other, "Petr"))
        coverage.addRemoteCells(other.hex, longArrayOf(CoverageGrid.cellOf(49.0, 15.0)))
        s.deleteGroup(g)
        assertThat(coverage.remoteCellCount()).isEqualTo(1)
        s.wipeAll()
        assertThat(coverage.remoteCellCount()).isEqualTo(0)
    }

    // ---------------------------------------------------------------------------------------------------- blobs

    @Test fun aBlobDownloadResumesAfterACrashBetweenTheFileWriteAndTheRowUpdate() = runBlocking<Unit> {
        val s = store(graph())
        val id = "0123456789abcdef0123456789abcdef"
        fun info(received: Long) = BlobInfo(id, g, o, 8, ByteArray(32) { 1 }, received, false, false, false, 5, 0)
        s.saveBlobInfo(info(0))
        assertThat(s.appendBlob(id, 0, byteArrayOf(1, 2, 3, 4))).isEqualTo(4L)
        // crash: the bytes reached the file, the row still says 0 received; the engine asks for offset 0 again
        assertThat(s.appendBlob(id, 0, byteArrayOf(1, 2, 3, 4))).isEqualTo(4L)
        s.saveBlobInfo(info(4))
        assertThat(s.appendBlob(id, 4, byteArrayOf(5, 6, 7, 8))).isEqualTo(8L)
        assertThat(s.readBlob(id, 0, 100)).isEqualTo(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        // an offset that matches neither the file nor the row is still refused
        try { s.appendBlob(id, 3, byteArrayOf(1)); error("appended out of order") } catch (_: IllegalArgumentException) { }
    }

    @Test fun thePhotoOfAFindSharedInTwoGroupsStaysReadable() = runBlocking<Unit> {
        val s = store(graph())
        val id = "abcdefabcdefabcdefabcdefabcdef12"
        val o2 = OutingId("11111111111111111111111111111111")
        s.saveBlobInfo(BlobInfo(id, g, o, 3, ByteArray(32), 0, false, true, false, 1, 0))
        s.appendBlob(id, 0, byteArrayOf(7, 8, 9))
        s.saveBlobInfo(BlobInfo(id, g, o, 3, ByteArray(32), 3, true, true, false, 1, 0))
        // BlobManager.storeOwn for the same photo in the second group re-registers the row under that group
        s.saveBlobInfo(BlobInfo(id, g2, o2, 3, ByteArray(32), 3, true, true, false, 2, 0))
        assertThat(s.readBlob(id, 0, 3)).isEqualTo(byteArrayOf(7, 8, 9))
        s.deleteGroup(g)
        assertThat(s.readBlob(id, 0, 3)).isEqualTo(byteArrayOf(7, 8, 9))
    }

    // ---------------------------------------------------------------------------------------------------- bounded storage

    @Test fun equivocationEvidenceKeepsOneConflictingEnvelopePerSeq() = runBlocking<Unit> {
        val s = store(graph())
        for (fill in 1..50) s.recordEquivocation(Envelope(g, o.hex, 0, friend, 7, 10, 5, ByteArray(32_000) { fill.toByte() }))
        s.recordEquivocation(Envelope(g, o.hex, 0, friend, 8, 10, 5, ByteArray(100) { 1 }))
        assertThat(s.equivocations(g).map { it.seq }).containsExactly(7L, 8L)
    }

    @Test fun eightMembersWithTenThousandEventsEachUseIndexedQueries() = runBlocking<Unit> {
        val graph = graph()
        val s = store(graph)
        val members = (1..8).map { MemberId("%032x".format(it)) }
        graph.db.withTransaction {
            for (m in members) for (seq in 1L..10_000L) if (seq != 5_000L) s.putEnvelope(Envelope(g, o.hex, 0, m, seq, 10, seq, ByteArray(40) { seq.toByte() }))
        }
        val t0 = System.nanoTime()
        val vv = s.versionVector(g)
        val streams = s.streams(g)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertThat(streams).hasSize(8)
        for (m in members) assertThat(vv.ranges(StreamId(o.hex, m)).ranges).containsExactly(1L..4_999L, 5_001L..10_000L).inOrder()
        assertWithMessage("vector + streams of 80k events took $ms ms").that(ms).isLessThan(10_000L)
        val sql = graph.db.openHelper.writableDatabase
        fun plan(q: String, vararg args: Any?): String = sql.query(q, args).use { c ->
            buildString { while (c.moveToNext()) append(c.getString(c.getColumnIndexOrThrow("detail"))).append('\n') }
        }
        val queries = listOf(
            plan("EXPLAIN QUERY PLAN SELECT scope, memberId, seq FROM group_events WHERE groupId = ? ORDER BY scope, memberId, seq", g.hex),
            plan("EXPLAIN QUERY PLAN SELECT DISTINCT scope, memberId FROM group_events WHERE groupId = ?", g.hex),
            plan("EXPLAIN QUERY PLAN SELECT DISTINCT memberId FROM group_events WHERE scope = ? ORDER BY memberId", o.hex),
            plan("EXPLAIN QUERY PLAN SELECT * FROM group_events WHERE scope = ? AND memberId = ? AND type IN (10, 11) AND compacted = 0 AND seq > ? ORDER BY seq LIMIT 32", o.hex, me.hex, 0),
            plan("EXPLAIN QUERY PLAN SELECT * FROM group_events WHERE scope = ? AND memberId = ? AND seq BETWEEN ? AND ? AND compacted = 0 ORDER BY seq LIMIT 32", o.hex, me.hex, 1, 9),
            plan("EXPLAIN QUERY PLAN DELETE FROM group_events WHERE groupId = ?", g.hex),
            plan("EXPLAIN QUERY PLAN SELECT * FROM group_finds WHERE outingId = ? ORDER BY findUuid", o.hex),
            plan("EXPLAIN QUERY PLAN SELECT * FROM group_track_points WHERE outingId = ? AND memberId = ? ORDER BY seq", o.hex, me.hex),
            plan("EXPLAIN QUERY PLAN UPDATE sessions SET groupOutingId = NULL WHERE groupOutingId IN (?)", o.hex),
        )
        for (p in queries) {
            assertWithMessage(p).that(p).contains("USING")
            assertWithMessage(p).that(Regex("SCAN (TABLE )?(group_events|group_finds|group_track_points|sessions)\\s*$", RegexOption.MULTILINE).containsMatchIn(p)).isFalse()
        }
    }

    @Test fun removingARangeOfTrackPointsKeepsTheRest() = runBlocking<Unit> {
        val s = store(graph())
        val pts = (1L..20_000L).map { TrackPoint(friend, it - 10_000, it, 1, 2, 3) }
        s.putTrackPoints(o, pts)
        s.deleteTrackPointRange(o, friend, -4_096, -1)
        val left = s.trackPoints(o, friend)
        assertThat(left).hasSize(20_000 - 4_096)
        assertThat(left.none { it.seq in -4_096L..-1L }).isTrue()
    }

    // ---------------------------------------------------------------------------------------------------- stored contents

    @Test fun thePublishableFlagSurvivesOnlyWhenItIsReallyTrue() = runBlocking<Unit> {
        val graph = graph()
        val s = store(graph)
        val dao = graph.db.groupDao()
        val sha = "ab".repeat(32)
        val cases = linkedMapOf(
            "" to false, "   " to false, "[]" to false, "null" to false, "{}" to false, "{\"publishable\":false}" to false,
            "{\"publishable\":1}" to false, "{\"photos\":\"x\",\"publishable\":true}" to true, "{\"publishable\":true}" to true,
            " {\"publishable\":true,\"photos\":[{\"id\":\"b\",\"sha\":\"$sha\",\"size\":4}]}" to true, "{\"publishable\":true" to false,
            "[{\"id\":\"b\"}]" to false, "\u0000\u0001" to false,
        )
        for ((i, e) in cases.entries.withIndex()) {
            dao.putFind(app.fieldtick.data.db.GroupFindRow("f$i", o.hex, friend.hex, 1, 1, 1, 1, "n", "", 1, 1, null, 0, e.key, false, null))
        }
        val got = s.finds(o).associateBy { it.findUuid }
        for ((i, e) in cases.entries.withIndex()) assertWithMessage("photoBlobsJson '${e.key}'").that(got.getValue("f$i").publishable).isEqualTo(e.value)
        // Write → read is exact, also with a full-size photo ref.
        val f = GroupFind("rt", o, friend, 1, 1, 1, 1, "n", "", 1, 1, null, 0, listOf(app.fieldtick.group.PhotoBlob("b1", ByteArray(32) { 2 }, 9, "b2", ByteArray(32) { 3 }, 99)), publishable = true)
        s.upsertFind(f)
        assertThat(s.finds(o).first { it.findUuid == "rt" }).isEqualTo(f.copy(savedFindId = null))
    }

    @Test fun anArchiveWithANonFiniteNumberStillEncodes() {
        val a = OutingArchive(
            "k", "g", "G", "O", 1, null, 2, emptyList(), emptyList(),
            listOf(ArchivedTrack("m", Double.NaN, 1, 2, null)), listOf(ArchivedCoverage("m", 1, Double.POSITIVE_INFINITY)),
        )
        val back = OutingArchiveJson.decode(OutingArchiveJson.encode(a))
        assertThat(back.tracks.single().distanceM).isEqualTo(0.0)
        assertThat(back.coverage.single().areaM2).isEqualTo(0.0)
    }

    // ---------------------------------------------------------------------------------------------------- durability

    @Test fun theWritingConnectionRunsWithSynchronousFull() = runBlocking<Unit> {
        val db = FieldTickDatabase.build(ctx, name = "review-sync.db")
        try {
            // Inside a write transaction Room holds the primary (writing) connection: that is the one the seq reservation uses.
            val level = db.withTransaction {
                db.openHelper.writableDatabase.execSQL("INSERT OR IGNORE INTO group_meta (id, hlc) VALUES (1, 0)")
                db.openHelper.writableDatabase.query("PRAGMA synchronous").use { it.moveToFirst(); it.getInt(0) }
            }
            assertThat(level).isEqualTo(2)
        } finally { db.close() }
    }
}
