package app.fieldtick.data.group

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.OutingArchiveJson
import app.fieldtick.data.OutingArchiveRepository
import app.fieldtick.data.T0
import app.fieldtick.data.TestGraph
import app.fieldtick.data.backup.BackupSource
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.Find
import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.softwareKey
import app.fieldtick.data.settings.SettingsRepository
import app.fieldtick.group.BlobInfo
import app.fieldtick.group.Envelope
import app.fieldtick.group.EventType
import app.fieldtick.group.Group
import app.fieldtick.group.GroupFind
import app.fieldtick.group.GroupId
import app.fieldtick.group.Member
import app.fieldtick.group.MemberId
import app.fieldtick.group.MemberState
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingState
import app.fieldtick.group.Role
import app.fieldtick.group.StreamId
import app.fieldtick.model.board.ArchiveKeys
import app.fieldtick.model.board.ArchivedFind
import app.fieldtick.model.board.ArchivedMember
import app.fieldtick.model.board.OutingArchive
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipFile

/**
 * Group verification round 2, area "data": deletion leaves nothing of friends behind (also after a crash between the database and
 * the files), the backup copy is checked rather than trusted, outing archives of any size stay readable and backed up, the start-up
 * purge treats a copied database like a restored one, and lookups stay indexed at the caps.
 */
@RunWith(RobolectricTestRunner::class)
class GroupDataRound2Test {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dirs = GroupDirs(ctx)
    private val g = GroupId("1234567890abcdef1234567890abcdef")
    private val g2 = GroupId("99999999999999999999999999999999")
    private val o = OutingId("fedcba0987654321fedcba0987654321")
    private val o2 = OutingId("11111111111111111111111111111111")
    private val me = MemberId("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    private val friend = MemberId("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
    private val open = ArrayList<TestGraph>()

    @After fun tearDown() {
        open.forEach { runCatching { it.close() } }
        scope.cancel(); dirs.deleteAll()
    }

    private fun graph(db: FieldTickDatabase = FieldTickDatabase.inMemory(ctx)) = TestGraph(db = db).also { open += it }
    private val fileKey = softwareKey()
    private fun keyFiles() = GroupKeyFiles(dirs.keysDir, AesGcmCipher({ fileKey }))
    private fun store(graph: TestGraph) = RoomGroupStore(graph.db, keyFiles(), dirs.blobsDir)
    private fun member(id: MemberId, name: String) = Member(id, ByteArray(65) { 1 }, ByteArray(65) { 2 }, name, 0, Role.MEMBER, MemberState.ACTIVE)
    private fun settings(name: String) = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "$name.preferences_pb") })
    private fun count(d: SQLiteDatabase, sql: String) = d.rawQuery(sql, null).use { it.moveToFirst(); it.getInt(0) }

    /** Every text and blob cell of every table of [d], as one string (to look for ids that must be gone). */
    private fun everyCell(d: SQLiteDatabase): String = buildString {
        val tables = d.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        for (t in tables) d.rawQuery("SELECT * FROM `$t`", null).use { c ->
            while (c.moveToNext()) for (i in 0 until c.columnCount) when (c.getType(i)) {
                android.database.Cursor.FIELD_TYPE_STRING -> append(c.getString(i)).append('|')
                android.database.Cursor.FIELD_TYPE_BLOB -> append(c.getBlob(i).toString(Charsets.ISO_8859_1)).append('|')
                else -> {}
            }
        }
    }

    private fun archive(friendFinds: Int, nameLength: Int = 8) = OutingArchive(
        outingKey = ArchiveKeys.outing(o.hex), groupKey = ArchiveKeys.group(g.hex), groupName = "Friends", outingName = "Walk",
        startMs = 1_000, endMs = 9_000, savedAtMs = T0,
        members = listOf(
            ArchivedMember(ArchiveKeys.member(g.hex, me.hex), "Me", 1, true, true),
            ArchivedMember(ArchiveKeys.member(g.hex, friend.hex), "Jana", 2, true, false, allowsPublicSharing = true),
        ),
        finds = listOf(ArchivedFind("mine-1", ArchiveKeys.member(g.hex, me.hex), 2_000, 500_000_000, 140_000_000, "Mine", 100, 1500)) +
            List(friendFinds) { i ->
                ArchivedFind("friend-find-$i", ArchiveKeys.member(g.hex, friend.hex), 4_242_424L + i, 501_234_567, 141_234_567, "Uraninite".padEnd(nameLength, 'x') + i, 987_654, 4321, publishable = true)
            },
        tracks = emptyList(), coverage = emptyList(),
    )

    // ------------------------------------------------------------------------------------------------ outing archives of any size

    /**
     * A member may share up to 5 000 finds per outing (names of up to 120 characters), so one archive can be several MiB of JSON:
     * more than an Android cursor window (2 MiB) holds. Such a row must neither break the leaderboards nor every later backup.
     */
    @Test fun anArchiveLargerThanACursorWindowStillReadsAndIsBackedUp() = runBlocking<Unit> {
        val graph = graph(FieldTickDatabase.build(ctx, name = "r2-big-archive.db"))
        val repo = OutingArchiveRepository(graph.db, Dispatchers.IO)
        val big = archive(friendFinds = 5_000, nameLength = 400)
        assertThat(OutingArchiveJson.encode(big).length).isGreaterThan(2 * 1024 * 1024)
        repo.save(big)
        repo.save(archive(friendFinds = 1).copy(outingKey = ArchiveKeys.outing(o2.hex)))
        assertThat(repo.all().map { it.finds.size }).containsExactly(5_001, 2)
        assertThat(repo.get(big.outingKey)!!.finds).hasSize(5_001)
        assertThat(repo.observeAll().first().map { it.finds.size }).containsExactly(5_001, 2)

        val backup = BackupSource(ctx, graph.db, settings("r2-big"), graph.files, Dispatchers.IO) { T0 }.createBackup()
        ZipFile(backup.file).use { z ->
            val copy = File(ctx.cacheDir, "r2-big-copy.db")
            z.getInputStream(z.getEntry("database/fieldtick.db")).use { i -> copy.outputStream().use { i.copyTo(it) } }
            val d = SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY)
            try {
                // both archives are in the copy, friends' finds reduced to counts (the reduced form fits easily)
                assertThat(count(d, "SELECT COUNT(*) FROM outing_archives")).isEqualTo(2)
                val json = d.rawQuery("SELECT json FROM outing_archives WHERE outingKey = ?", arrayOf(big.outingKey)).use { it.moveToFirst(); it.getString(0) }
                val scrubbed = OutingArchiveJson.decode(json)
                assertThat(scrubbed.finds).hasSize(5_001)
                assertThat(json).doesNotContain("Uraninite")
            } finally { d.close(); copy.delete() }
        }
    }

    /** The JSON is read in pieces counted in characters: names with characters outside the BMP (two UTF-16 units) stay whole. */
    @Test fun anArchiveReadInPiecesKeepsEveryCharacter() = runBlocking<Unit> {
        val graph = graph()
        val repo = OutingArchiveRepository(graph.db, Dispatchers.IO)
        val a = archive(friendFinds = 5_000).let { x -> x.copy(finds = x.finds.mapIndexed { i, f -> f.copy(name = "\uD83E\uDEA8 Rock é $i ".repeat(6)) }) }
        assertThat(OutingArchiveJson.encode(a).length).isGreaterThan(3 * OutingArchiveRepository.JSON_PART_CHARS)
        repo.save(a)
        assertThat(repo.get(a.outingKey)).isEqualTo(a)
    }

    // ------------------------------------------------------------------------------------------------ backup contents

    /** PRIVACY.md: friends' finds are "only counted" in the backup (no name, position, dose rate, ratio, time or consent flag). */
    @Test fun theBackupKeepsFriendsFindsOnlyAsCounts() = runBlocking<Unit> {
        val graph = graph(FieldTickDatabase.build(ctx, name = "r2-counts.db"))
        OutingArchiveRepository(graph.db, Dispatchers.IO).save(archive(friendFinds = 3))
        val backup = BackupSource(ctx, graph.db, settings("r2-counts"), graph.files, Dispatchers.IO) { T0 }.createBackup()
        ZipFile(backup.file).use { z ->
            val copy = File(ctx.cacheDir, "r2-counts-copy.db")
            z.getInputStream(z.getEntry("database/fieldtick.db")).use { i -> copy.outputStream().use { i.copyTo(it) } }
            val d = SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY)
            try {
                val a = OutingArchiveJson.decode(d.rawQuery("SELECT json FROM outing_archives", null).use { it.moveToFirst(); it.getString(0) })
                val friends = a.finds.filter { it.memberKey == ArchiveKeys.member(g.hex, friend.hex) }
                assertThat(friends).hasSize(3)
                for (f in friends) {
                    assertThat(f.name).isEmpty(); assertThat(f.latE7).isNull(); assertThat(f.doseNSvH).isEqualTo(0L); assertThat(f.ratioMilli).isNull()
                    assertWithMessage("a friend's find time stays out of the backup").that(f.tMs).isEqualTo(a.startMs)
                    assertThat(f.publishable).isFalse()
                }
                assertThat(a.members.single { it.name == "Jana" }.allowsPublicSharing).isFalse()
                // my own find stays whole, display names stay
                assertThat(a.finds.single { it.uuid == "mine-1" }.tMs).isEqualTo(2_000L)
                assertThat(a.members.map { it.name }).containsExactly("Me", "Jana")
                val everything = everyCell(d)
                for (s in listOf("Uraninite", "4242424", "987654", "501234567", "friend-find-")) assertWithMessage(s).that(everything).doesNotContain(s)
            } finally { d.close(); copy.delete() }
        }
    }

    /** The backup copy is checked after the purge: a copy that still holds group or friend data is never zipped. */
    @Test fun aCopyThatStillHoldsGroupDataIsRefused() = runBlocking<Unit> {
        val file = File(ctx.cacheDir, "r2-unpurged.db").apply { delete() }
        val graph = graph(FieldTickDatabase.build(ctx, name = file.path))
        val s = store(graph)
        s.saveGroup(Group(g, "Friends", me, me, 0, 1))
        graph.finds.create(Find(uuid = "kept-1", wallMs = 5, lat = 50.0, lon = 14.0, name = "Rock", originTripUuid = "group:${o.hex}:${friend.hex}", originLabel = "Walk · Jana"))
        graph.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        graph.close(); open -= graph
        assertWithMessage("an unpurged copy passed").that(runCatching { GroupDataGuard.assertPurged(file) }.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
        GroupDataGuard.purgeDatabaseFile(file)
        GroupDataGuard.assertPurged(file)
        // a kept find whose origin still names the outing and its owner is refused too
        val d = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
        try { d.execSQL("UPDATE finds SET originTripUuid = 'group:${o.hex}:${friend.hex}'") } finally { d.close() }
        assertWithMessage("a raw kept origin passed").that(runCatching { GroupDataGuard.assertPurged(file) }.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
        file.delete()
    }

    /** A backup interrupted by a crash leaves an unscrubbed database copy in its work directory: the next backup removes it. */
    @Test fun aStaleBackupWorkDirectoryIsRemoved() = runBlocking<Unit> {
        val graph = graph(FieldTickDatabase.build(ctx, name = "r2-work.db"))
        val stale = File(graph.files.backupsDir, ".work-123").apply { mkdirs() }
        File(stale, "fieldtick.db").writeText("unscrubbed")
        BackupSource(ctx, graph.db, settings("r2-work"), graph.files, Dispatchers.IO) { T0 }.createBackup()
        assertThat(stale.exists()).isFalse()
        assertThat(graph.files.backupsDir.listFiles().orEmpty().filter { it.name.startsWith(".work-") }).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ deleting a group

    /** "Delete friends' data": no friend's member id (nor the group's or outing's id) is left anywhere in the database. */
    @Test fun deletingAGroupLeavesNoFriendIdInTheDatabaseButKeepsMySeqReservation() = runBlocking<Unit> {
        val file = File(ctx.cacheDir, "r2-delete.db").apply { delete() }
        val graph = graph(FieldTickDatabase.build(ctx, name = file.path))
        val s = store(graph)
        s.saveGroup(Group(g, "Friends", me, me, 0, 1))
        s.upsertMember(g, member(me, "Me")); s.upsertMember(g, member(friend, "Jana"))
        s.saveOuting(Outing(o, g, "Walk", 1, 2, me, 0, OutingState.ENDED, null, true))
        for (seq in 1L..20L) s.putEnvelope(Envelope(g, o.hex, 0, friend, seq, EventType.FIX, seq, ByteArray(40) { 3 }))
        val mine = StreamId(o.hex, me)
        s.reserveSeqBlock(mine, 16)
        s.reserveSeqBlock(StreamId(g.hex, me), 8)
        // compaction of the friend's stream creates its seq row (the compaction mark)
        s.markCompacted(StreamId(o.hex, friend), 11)
        s.saveKv(g, "kept", byteArrayOf(1)); s.saveKv(g, "dirty", byteArrayOf(2))
        s.deleteGroup(g)
        assertThat(s.seqReserved(mine)).isEqualTo(16L)
        assertThat(s.seqReserved(StreamId(g.hex, me))).isEqualTo(8L)
        assertThat(s.loadKv(g, "kept")).isNull(); assertThat(s.loadKv(g, "dirty")).isNull()
        graph.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        val d = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            assertWithMessage("a friend's member id after Delete").that(everyCell(d)).doesNotContain(friend.hex)
        } finally { d.close() }
    }

    /**
     * The group's rows go in one transaction and its files right after: a crash in between must not leave friends' photos and the
     * group keys on disk for good. The next store that loads the groups removes the files of groups the database no longer has.
     */
    @Test fun filesOfADeletedGroupLeftByACrashAreRemovedOnTheNextLoad() = runBlocking<Unit> {
        val graph = graph()
        val s = store(graph)
        s.saveGroup(Group(g2, "Club", me, me, 0, 2))
        s.saveKey(g2, g2.hex, 0, ByteArray(32) { 1 })
        // what a crash after the delete transaction leaves: key files and a blob directory of group g, no row of it
        keyFiles().save(g.hex, g.hex, 0, ByteArray(32) { 7 })
        val orphanBlob = File(File(dirs.blobsDir, g.hex), "abcdef0123456789abcdef0123456789").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        // the photo of a find shared in both groups: its row moved to g2 but the move of the file was interrupted (rowFile recovers it)
        val strayId = "0123456789abcdef0123456789abcdef"
        s.saveBlobInfo(BlobInfo(strayId, g2, o2, 3, ByteArray(32), 3, true, true, false, 1, 0))
        val stray = File(File(dirs.blobsDir, g.hex), strayId).apply { writeBytes(byteArrayOf(7, 8, 9)) }

        val fresh = store(graph)
        assertThat(fresh.groups().map { it.id }).containsExactly(g2)
        assertThat(File(dirs.keysDir, g.hex).exists()).isFalse()
        assertThat(orphanBlob.exists()).isFalse()
        assertThat(File(dirs.keysDir, g2.hex).exists()).isTrue()
        assertThat(fresh.loadKey(g2, g2.hex, 0)).isNotNull()
        // the stray photo of the other group is still readable (moved into place, not deleted)
        assertThat(fresh.readBlob(strayId, 0, 3)).isEqualTo(byteArrayOf(7, 8, 9))
        assertThat(stray.exists()).isFalse()
    }

    // ------------------------------------------------------------------------------------------------ start-up purge

    /**
     * A database copied from another install (device transfer on an OEM that ignores the rules) is purged at start like a restored
     * one: besides the group tables, the outing archives keep friends' finds only as counts and kept finds' origins lose the raw ids.
     */
    @Test fun theStartUpPurgeScrubsArchivesAndKeptOriginsLikeARestore() = runBlocking<Unit> {
        val graph = graph()
        val s = store(graph)
        s.saveGroup(Group(g, "Friends", me, me, 0, 1))
        OutingArchiveRepository(graph.db, Dispatchers.IO).save(archive(friendFinds = 2))
        graph.finds.create(Find(uuid = "kept-1", wallMs = 5, lat = 50.0, lon = 14.0, name = "Rock", originTripUuid = "group:${o.hex}:${friend.hex}", originLabel = "Walk · Jana"))
        s.wipeAll()
        GroupDataGuard.purgeLiveDatabase(graph.db.openHelper.writableDatabase)
        val a = OutingArchiveRepository(graph.db, Dispatchers.IO).all().single()
        assertThat(a.finds.filter { it.name.startsWith("Uraninite") }).isEmpty()
        assertThat(a.finds.single { it.uuid == "mine-1" }.name).isEqualTo("Mine")
        val origin = graph.db.openHelper.writableDatabase.query("SELECT originTripUuid FROM finds WHERE uuid = 'kept-1'").use { it.moveToFirst(); it.getString(0) }
        assertThat(origin).isEqualTo("group:" + ArchiveKeys.outing(o.hex))
    }

    // ------------------------------------------------------------------------------------------------ indices at the caps

    @Test fun findLookupsByUuidUseAnIndex() = runBlocking<Unit> {
        val graph = graph()
        val sql = graph.db.openHelper.writableDatabase
        fun plan(q: String, vararg args: Any?): String = sql.query("EXPLAIN QUERY PLAN $q", args).use { c ->
            buildString { while (c.moveToNext()) append(c.getString(c.getColumnIndexOrThrow("detail"))).append('\n') }
        }
        for (p in listOf(
            plan("SELECT savedFindId FROM group_finds WHERE findUuid = ? AND savedFindId IS NOT NULL LIMIT 1", "u"),
            plan("UPDATE group_finds SET savedFindId = ? WHERE findUuid = ?", 1, "u"),
        )) {
            assertWithMessage(p).that(Regex("SCAN (TABLE )?group_finds\\s*$", RegexOption.MULTILINE).containsMatchIn(p)).isFalse()
        }
    }

    /** 8 members x 10 000 events with compaction and rejections at the caps: every write stays fast. */
    @Test fun compactionAndRejectionsAtTheCapsStayFast() = runBlocking<Unit> {
        val graph = graph()
        val s = store(graph)
        val members = (1..8).map { MemberId("%032x".format(it)) }
        graph.db.withTransaction {
            for (m in members) for (seq in 1L..10_000L) s.putEnvelope(Envelope(g, o.hex, 0, m, seq, if (seq % 50 == 0L) EventType.FIND else EventType.FIX, seq, ByteArray(60) { seq.toByte() }))
        }
        var t0 = System.nanoTime()
        for (m in members) s.markCompacted(StreamId(o.hex, m), 9_000)
        val compactMs = (System.nanoTime() - t0) / 1_000_000
        // a malicious member's stream at the rejection cap (4 096 rejected rows after its 10 000 events)
        val bad = members.first()
        // Timed in two halves: wall-clock limits are machine-dependent (CI runners, a loaded laptop), so the real guard is
        // that a rejection does not get slower as the stream fills up (no per-call COUNT/scan), plus a generous ceiling.
        t0 = System.nanoTime()
        for (seq in 10_001L..12_100L) s.putRejected(Envelope(g, o.hex, 0, bad, seq, EventType.FIX, seq, ByteArray(60)))
        val firstHalfMs = (System.nanoTime() - t0) / 1_000_000
        val t1 = System.nanoTime()
        for (seq in 12_101L..14_200L) s.putRejected(Envelope(g, o.hex, 0, bad, seq, EventType.FIX, seq, ByteArray(60)))
        val secondHalfMs = (System.nanoTime() - t1) / 1_000_000
        val rejectMs = firstHalfMs + secondHalfMs
        val vv = s.versionVector(g)
        assertThat(vv.ranges(StreamId(o.hex, bad)).ranges).containsExactly(1L..(10_000L + app.fieldtick.group.Limits.MAX_REJECTED_PER_STREAM))
        assertThat(s.envelopes(StreamId(o.hex, members[1]), 1, 9_000, 10_000).map { it.type }.toSet()).containsExactly(EventType.FIND)
        assertWithMessage("compacting 8 x 9 000 fixes took $compactMs ms").that(compactMs).isLessThan(60_000L)
        assertWithMessage("the second 2 100 rejections ($secondHalfMs ms) are not much slower than the first ($firstHalfMs ms)")
            .that(secondHalfMs).isAtMost(3 * firstHalfMs + 1_000L)
        assertWithMessage("4 200 rejections took $rejectMs ms").that(rejectMs).isLessThan(30_000L)
        println("r2 timing: compaction $compactMs ms, rejections $rejectMs ms")
        // What a compacted row still costs (row, hash and three keys): the log keeps every seq so `have` stays derivable (4.6).
        val sql = graph.db.openHelper.writableDatabase
        sql.execSQL("VACUUM")
        val bytes = sql.query("PRAGMA page_count").use { it.moveToFirst(); it.getLong(0) } * sql.query("PRAGMA page_size").use { it.moveToFirst(); it.getLong(0) }
        println("r2 size: ${bytes / (8 * 10_000 + 4_096)} bytes per group_events row after compaction (database $bytes bytes)")
    }

    /** The group's finds in a rebuild (upsert of every find of an outing) stay fast with many finds kept on the phone. */
    @Test fun upsertingFindsStaysFastWithManyFindsStored() = runBlocking<Unit> {
        val graph = graph()
        val s = store(graph)
        val members = (1..8).map { MemberId("%032x".format(it)) }
        val outings = (1..10).map { OutingId("%032x".format(100 + it)) }
        graph.db.withTransaction {
            for (oo in outings) for (m in members) for (i in 0 until 500) s.upsertFind(GroupFind("${m.hex}-${oo.hex}-$i", oo, m, 1, 1, 1, 1, "n", "", 1, 1, null, 0))
        }
        val t0 = System.nanoTime()
        for (m in members) for (i in 0 until 500) s.upsertFind(GroupFind("${m.hex}-new-$i", o, m, 1, 1, 1, 1, "n", "", 1, 1, null, 0))
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("r2 timing: 4 000 find upserts over 40 000 stored finds $ms ms")
        assertWithMessage("4 000 find upserts over 40 000 stored finds took $ms ms").that(ms).isLessThan(30_000L) // generous ceiling; the index itself is asserted structurally (EXPLAIN QUERY PLAN) above
    }

    /** A member who equivocates on every seq keeps at most a few evidence rows per stream, the earliest ones (data report #13). */
    @Test fun equivocationEvidenceIsCappedPerStream() = runBlocking<Unit> {
        val s = store(graph())
        val other = MemberId("cccccccccccccccccccccccccccccccc")
        for (seq in 1L..200L) for (fill in 1..3) s.recordEquivocation(Envelope(g, o.hex, 0, friend, seq, EventType.FIX, seq, ByteArray(32_000) { fill.toByte() }))
        s.recordEquivocation(Envelope(g, o.hex, 0, other, 5, EventType.FIX, 5, ByteArray(40) { 9 }))
        s.recordEquivocation(Envelope(g, g.hex, 0, friend, 1, EventType.FIX, 1, ByteArray(40) { 9 }))
        val kept = s.equivocations(g)
        val friendsOuting = kept.filter { it.writer == friend && it.scope == o.hex }
        assertThat(friendsOuting.map { it.seq }).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L).inOrder()
        assertThat(friendsOuting.all { it.bytes[0] == 1.toByte() }).isTrue()
        // other streams have their own allowance
        assertThat(kept.count { it.writer == other }).isEqualTo(1)
        assertThat(kept.count { it.writer == friend && it.scope == g.hex }).isEqualTo(1)
    }
}
