package app.fieldtick.data.group

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.OutingArchiveJson
import app.fieldtick.data.OutingArchiveRepository
import app.fieldtick.data.T0
import app.fieldtick.data.TestGraph
import app.fieldtick.data.backup.BackupSource
import app.fieldtick.data.backup.PendingRestore
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.softwareKey
import app.fieldtick.data.settings.SettingsRepository
import app.fieldtick.group.Capabilities
import app.fieldtick.group.Group
import app.fieldtick.group.GroupFind
import app.fieldtick.group.GroupId
import app.fieldtick.group.Member
import app.fieldtick.group.MemberId
import app.fieldtick.group.MemberState
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingSnapshot
import app.fieldtick.group.OutingState
import app.fieldtick.group.Role
import app.fieldtick.group.SyncStatus
import app.fieldtick.group.TrackPoint
import app.fieldtick.group.board.OutingArchiver
import app.fieldtick.group.board.ViewerFind
import app.fieldtick.model.board.BoardKind
import app.fieldtick.model.board.Leaderboards
import app.fieldtick.model.coverage.CoverageGrid
import com.google.common.truth.Truth.assertThat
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

@RunWith(RobolectricTestRunner::class)
class OutingArchiveBackupTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dirs = GroupDirs(ctx)
    private val gid = GroupId("1234567890abcdef1234567890abcdef")
    private val oid = OutingId("fedcba0987654321fedcba0987654321")
    private val me = MemberId("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    private val friend = MemberId("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")

    @After fun tearDown() { scope.cancel(); dirs.deleteAll() }

    private fun member(id: MemberId, name: String, caps: Int) =
        Member(id, ByteArray(65) { 1 }, ByteArray(65) { 2 }, name, 0xFF112233.toInt(), Role.MEMBER, MemberState.ACTIVE, capabilities = caps)

    private fun snapshot(): OutingSnapshot {
        val outing = Outing(oid, gid, "Sunday walk", 1_000, 9_000, me, 0, OutingState.ENDED, null, false)
        val pts = listOf(
            TrackPoint(friend, 1, 1_000, 500_000_000, 140_000_000, 50, 120),
            TrackPoint(friend, 2, 61_000, 500_005_000, 140_000_000, 50, 300),
        )
        val finds = listOf(
            GroupFind("f-1", oid, friend, 2_000, 500_000_000, 140_000_000, 40, "Rock", "note", 900, 77, 3000, 1, publishable = true),
            GroupFind("f-2", oid, me, 3_000, null, null, 0, "Mine", "", 100, 10, null, 0),
        )
        return OutingSnapshot(
            outing, listOf(member(me, "Me", 0), member(friend, "Jana", Capabilities.HAS_DETECTOR)), emptyMap(),
            mapOf(friend to pts), finds, SyncStatus(),
        )
    }

    private fun archive() = OutingArchiver.fromSnapshot(
        snapshot(), gid.hex, "Friends", me,
        coverage = mapOf(CoverageGrid.cellOf(50.0, 14.0) to friend, CoverageGrid.cellOf(50.0, 14.001) to friend),
        savedAtMs = T0,
        viewerFinds = listOf(ViewerFind("p-1", 4_000, null, null, "Secret spot", 5.0, 9.0)),
    )

    @Test fun archiverKeepsOnlyNonSecretSummaryAndPseudonymousKeys() {
        val a = archive()
        assertThat(a.members.map { it.name }).containsExactly("Me", "Jana")
        assertThat(a.members.first { it.name == "Jana" }.hasDetector).isTrue()
        assertThat(a.finds.map { it.uuid }).containsExactly("f-1", "f-2")
        assertThat(a.finds.first { it.uuid == "f-1" }.ratioMilli).isEqualTo(3000)
        // the consent flags travel into the archive (the leaderboard exports read them)
        assertThat(a.finds.first { it.uuid == "f-1" }.publishable).isTrue()
        assertThat(a.finds.first { it.uuid == "f-2" }.publishable).isFalse()
        assertThat(a.members.first { it.name == "Jana" }.allowsPublicSharing).isFalse()
        assertThat(a.tracks.single().distanceM).isGreaterThan(50.0)
        assertThat(a.tracks.single().maxDoseNSvH).isEqualTo(300L)
        assertThat(a.coverage.single().cells).isEqualTo(2)
        assertThat(a.coverage.single().areaM2).isGreaterThan(10.0)
        val json = OutingArchiveJson.encode(a)
        for (raw in listOf(gid.hex, oid.hex, me.hex, friend.hex, "Secret spot", "p-1")) assertThat(json).doesNotContain(raw)
        // Round trip drops only the transient private list.
        assertThat(OutingArchiveJson.decode(json)).isEqualTo(a.copy(viewerPrivateFinds = emptyList()))
        // The viewer's own private find is on the viewer's own board, nobody else's.
        val own = Leaderboards.compute(listOf(a), includeViewerPrivate = true).board(BoardKind.FAIR)!!.entries.first()
        assertThat(own.isMe).isTrue()
        assertThat(own.privateToMe).isTrue()
        assertThat(Leaderboards.compute(listOf(a)).board(BoardKind.FAIR)!!.entries.first().name).isEqualTo("Jana")
    }

    @Test fun theConsentFlagsRoundTripAndOldArchivesReadAsNotPublic() {
        val m = app.fieldtick.model.board.ArchivedMember("k1", "Jana", 1, true, false, allowsPublicSharing = true)
        val f = app.fieldtick.model.board.ArchivedFind("u1", "k1", 5, 1, 2, "Fluorite", 300, 2000, publishable = true)
        val a = app.fieldtick.model.board.OutingArchive("o", "g", "G", "O", 1, 2, 3, listOf(m), listOf(f, f.copy(uuid = "u2", publishable = false)), emptyList(), emptyList())
        assertThat(OutingArchiveJson.decode(OutingArchiveJson.encode(a))).isEqualTo(a)
        val legacy = """{"v":1,"outing":"o","group":"g","start":1,"members":[{"k":"k1","n":"Jana","c":1,"d":true,"me":false}],"finds":[{"u":"u1","k":"k1","t":5,"n":"F","d":300,"r":null}]}"""
        val old = OutingArchiveJson.decode(legacy)
        assertThat(old.members.single().allowsPublicSharing).isFalse()
        assertThat(old.finds.single().publishable).isFalse()
    }

    @Test fun archiveSurvivesBackupAndRestoreWhileGroupDataAndSecretsStayOut() = runBlocking<Unit> {
        val graph = TestGraph(db = FieldTickDatabase.build(ctx))
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "arch.preferences_pb") })
        val store = RoomGroupStore(graph.db, GroupKeyFiles(dirs.keysDir, AesGcmCipher({ softwareKey() })), dirs.blobsDir)
        store.saveGroup(Group(gid, "Friends", me, me, 0, 1))
        store.saveOuting(Outing(oid, gid, "Sunday walk", 1_000, 9_000, me, 0, OutingState.ENDED, null, false))
        store.upsertMember(gid, member(friend, "Jana", Capabilities.HAS_DETECTOR))
        store.saveKey(gid, gid.hex, 0, ByteArray(32) { 9 })
        val repo = OutingArchiveRepository(graph.db, Dispatchers.IO)
        val a = archive()
        repo.save(a)
        repo.save(a.copy(outingName = "Sunday walk (updated)"))
        assertThat(repo.count()).isEqualTo(1)

        val backup = BackupSource(ctx, graph.db, settings, graph.files, Dispatchers.IO) { T0 }.createBackup()
        ZipFile(backup.file).use { z ->
            val db = z.getInputStream(z.getEntry("database/fieldtick.db")).readBytes()
            val everything = db.toString(Charsets.ISO_8859_1) + z.getInputStream(z.getEntry("settings.json")).readBytes().decodeToString() +
                z.getInputStream(z.getEntry("manifest.json")).readBytes().decodeToString()
            // no raw id, no private find, no friend's find uuid (its name, position and dose are checked after the restore)
            for (raw in listOf(gid.hex, oid.hex, me.hex, friend.hex, "Secret spot", "f-1")) assertThat(everything).doesNotContain(raw)
            assertThat(everything).contains("Sunday walk (updated)")
            assertThat(everything).contains("Mine")
            val copy = File(ctx.cacheDir, "arch-copy.db").apply { writeBytes(db) }
            val d = android.database.sqlite.SQLiteDatabase.openDatabase(copy.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)
            try {
                for (t in GroupDataGuard.GROUP_TABLES) d.rawQuery("SELECT COUNT(*) FROM $t", null).use { it.moveToFirst(); assertThat(it.getInt(0)).isEqualTo(0) }
                d.rawQuery("SELECT COUNT(*) FROM outing_archives", null).use { it.moveToFirst(); assertThat(it.getInt(0)).isEqualTo(1) }
            } finally { d.close(); copy.delete() }
        }

        BackupSource(ctx, graph.db, settings, graph.files, Dispatchers.IO) { T0 + 3_600_000 }.stageRestore(backup.file)
        graph.close()
        assertThat(PendingRestore.confirm(ctx, T0 + 3_600_000)).isTrue()
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = graph.files.photosDir)).isTrue()
        val g2 = TestGraph(db = FieldTickDatabase.build(ctx))
        try {
            val restored = OutingArchiveRepository(g2.db, Dispatchers.IO).all().single()
            assertThat(restored.outingName).isEqualTo("Sunday walk (updated)")
            assertThat(restored.finds).hasSize(2)
            // the user's own find comes back whole; a friend's only as a count (C4): no name, position, dose or ratio
            assertThat(restored.finds.single { it.name == "Mine" }.doseNSvH).isEqualTo(100L)
            val friends = restored.finds.single { it.name != "Mine" }
            assertThat(friends.name).isEmpty(); assertThat(friends.latE7).isNull(); assertThat(friends.lonE7).isNull()
            assertThat(friends.doseNSvH).isEqualTo(0L); assertThat(friends.ratioMilli).isNull(); assertThat(friends.publishable).isFalse()
            assertThat(restored.tracks.single().maxDoseNSvH).isNull()
            assertThat(restored.tracks.single().distanceM).isGreaterThan(50.0)
            assertThat(restored.members.map { it.name }).containsExactly("Me", "Jana")
            val boards = Leaderboards.compute(listOf(restored))
            assertThat(boards.board(BoardKind.FINDS)!!.entries.single { it.name == "Jana" }.value).isEqualTo(1.0)
            assertThat(boards.board(BoardKind.HOTTEST)!!.entries.single { it.name == "Jana" }.rank).isNull()
            assertThat(boards.board(BoardKind.WALK)!!.entries.single { it.name == "Jana" }.rank).isEqualTo(1)
            assertThat(RoomGroupStore(g2.db, GroupKeyFiles(dirs.keysDir, AesGcmCipher({ softwareKey() }))).groups()).isEmpty()
        } finally { g2.close() }
    }
}
