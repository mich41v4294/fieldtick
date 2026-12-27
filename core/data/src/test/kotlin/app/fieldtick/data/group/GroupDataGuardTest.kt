package app.fieldtick.data.group

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.T0
import app.fieldtick.data.TestGraph
import app.fieldtick.data.backup.BackupSource
import app.fieldtick.data.backup.PendingRestore
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.softwareKey
import app.fieldtick.data.settings.SettingsRepository
import app.fieldtick.group.Envelope
import app.fieldtick.group.Group
import app.fieldtick.group.GroupId
import app.fieldtick.group.MemberId
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
class GroupDataGuardTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dirs = GroupDirs(ctx)
    private val g = GroupId("00000000000000000000000000000001")
    private val o = OutingId("00000000000000000000000000000002")
    private val me = MemberId("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")

    @After fun tearDown() { scope.cancel(); dirs.deleteAll() }

    private fun count(db: SQLiteDatabase, sql: String) = db.rawQuery(sql, null).use { it.moveToFirst(); it.getInt(0) }

    private fun fill(graph: TestGraph): RoomGroupStore = runBlocking {
        val store = RoomGroupStore(graph.db, GroupKeyFiles(dirs.keysDir, AesGcmCipher({ softwareKey() })), dirs.blobsDir)
        store.saveGroup(Group(g, "Friends", me, me, 0, 1))
        store.saveOuting(Outing(o, g, "Walk", 1, null, me, 0, OutingState.ACTIVE, null, true))
        store.putEnvelope(Envelope(g, o.hex, 0, me, 1, 10, 5, ByteArray(60) { 3 }))
        store.reserveSeqBlock(app.fieldtick.group.StreamId(o.hex, me), 64)
        store.saveKey(g, g.hex, 0, ByteArray(32) { 9 })
        File(dirs.blobsDir, g.hex).apply { mkdirs(); File(this, "b").writeText("x") }
        val rec = graph.sessions.startSession("RC-110-1", "RC-110", "4.15", name = "Walk")
        rec.finish()
        graph.db.openHelper.writableDatabase.execSQL("UPDATE sessions SET groupOutingId = '${o.hex}'")
        store
    }

    @Test fun backupContainsNoGroupDataButKeepsSessions() = runBlocking<Unit> {
        val graph = TestGraph(db = FieldTickDatabase.build(ctx, name = "guard-backup.db"))
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "guard.preferences_pb") })
        val store = fill(graph)
        val archive = BackupSource(ctx, graph.db, settings, graph.files, Dispatchers.IO) { T0 }.createBackup()
        ZipFile(archive.file).use { z ->
            val names = z.entries().toList().map { it.name }
            assertThat(names.none { "group" in it }).isTrue()
            assertThat(z.getInputStream(z.getEntry("manifest.json")).readBytes().decodeToString()).doesNotContain("group")
            val copy = File(ctx.cacheDir, "guard-copy.db")
            z.getInputStream(z.getEntry("database/fieldtick.db")).use { i -> copy.outputStream().use { i.copyTo(it) } }
            val d = SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY)
            try {
                for (t in GroupDataGuard.GROUP_TABLES) assertThat(count(d, "SELECT COUNT(*) FROM $t")).isEqualTo(0)
                assertThat(count(d, "SELECT COUNT(*) FROM sessions")).isEqualTo(1)
                assertThat(count(d, "SELECT COUNT(*) FROM sessions WHERE groupOutingId IS NOT NULL")).isEqualTo(0)
            } finally { d.close(); copy.delete() }
            // not even a leftover of the content in the file's free pages
            assertThat(copy.exists()).isFalse()
        }
        // The live database is untouched.
        assertThat(store.groups()).hasSize(1)
        assertThat(count(graph.db.openHelper.readableDatabase.let { SQLiteDatabase.openDatabase(ctx.getDatabasePath("guard-backup.db").path, null, SQLiteDatabase.OPEN_READONLY) }, "SELECT COUNT(*) FROM sessions WHERE groupOutingId IS NOT NULL")).isEqualTo(1)
        graph.close()
    }

    @Test fun restoreYieldsNoGroupsWipesIdentityAndKeepsSessions() = runBlocking<Unit> {
        val graph = TestGraph(db = FieldTickDatabase.build(ctx))
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "guard2.preferences_pb") })
        fill(graph)
        val archive = BackupSource(ctx, graph.db, settings, graph.files, Dispatchers.IO) { T0 }.createBackup()
        val later = BackupSource(ctx, graph.db, settings, graph.files, Dispatchers.IO) { T0 + 3_600_000 }
        later.stageRestore(archive.file)
        graph.close()
        assertThat(PendingRestore.confirm(ctx, T0 + 3_600_000)).isTrue()
        var wiped = 0
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = graph.files.photosDir, groupWiper = { wiped++ })).isTrue()
        assertThat(wiped).isEqualTo(1)
        assertThat(dirs.keysDir.exists()).isFalse()
        assertThat(dirs.blobsDir.exists()).isFalse()
        val g2 = TestGraph(db = FieldTickDatabase.build(ctx))
        try {
            val store = RoomGroupStore(g2.db, GroupKeyFiles(dirs.keysDir, AesGcmCipher({ softwareKey() })))
            assertThat(store.groups()).isEmpty()
            assertThat(store.seqReserved(app.fieldtick.group.StreamId(o.hex, me))).isEqualTo(0L)
            assertThat(g2.db.openHelper.readableDatabase.query("SELECT COUNT(*), COUNT(groupOutingId) FROM sessions").use { it.moveToFirst(); it.getInt(0) to it.getInt(1) })
                .isEqualTo(1 to 0)
        } finally { g2.close() }
    }

    @Test fun purgeAfterRestoreClearsAGroupDatabaseFile() = runBlocking<Unit> {
        val graph = TestGraph(db = FieldTickDatabase.build(ctx, name = "guard-file.db"))
        fill(graph)
        graph.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        val copy = File(ctx.cacheDir, "guard-purge.db").also { it.delete() }
        ctx.getDatabasePath("guard-file.db").copyTo(copy)
        graph.close()
        var wiped = false
        GroupDataGuard.purgeAfterRestore(copy, dirs, { wiped = true })
        assertThat(wiped).isTrue()
        val d = SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            for (t in GroupDataGuard.GROUP_TABLES) assertThat(count(d, "SELECT COUNT(*) FROM $t")).isEqualTo(0)
            assertThat(count(d, "SELECT COUNT(*) FROM sessions WHERE groupOutingId IS NOT NULL")).isEqualTo(0)
            assertThat(count(d, "SELECT COUNT(*) FROM sessions")).isEqualTo(1)
        } finally { d.close() }
    }

    /** A holder over two in-memory software identities, to see whether the identity was loaded. */
    private fun holder(): IdentityKeyHolder {
        val dir = File(ctx.cacheDir, "guard-id-${System.nanoTime()}")
        val cipher = AesGcmCipher({ softwareKey() })
        return IdentityKeyHolder(SoftwareFileIdentityBackend(File(dir, "p.bin"), cipher), SoftwareFileIdentityBackend(File(dir, "f.bin"), cipher))
    }

    @Test fun groupDataWithoutAnIdentityIsPurgedOnStart() = runBlocking<Unit> {
        // A device-to-device transfer (or an old adb backup) carried the database, never the Keystore or noBackupFilesDir.
        val graph = TestGraph(db = FieldTickDatabase.build(ctx, name = "guard-transfer.db"))
        try {
            val store = fill(graph)
            graph.db.coverageDao().insertRemote(listOf(app.fieldtick.data.db.CoverageRemoteRow("b".repeat(32), 1, 2)))
            graph.db.openHelper.writableDatabase.execSQL("UPDATE sessions SET groupOutingId = '${o.hex}'")
            var wiped = 0
            val result = GroupDataGuard.checkOnStart(
                groupDataExists = { store.groups().isNotEmpty() || store.hasFriendData() },
                identity = { GroupDataGuard.IdentityPresence.ABSENT },
                identityLoaded = { false },
                purgeGroupData = { store.wipeAll(); GroupDataGuard.purgeLiveDatabase(graph.db.openHelper.writableDatabase); dirs.deleteAll() },
                wiper = { wiped++ },
            )
            assertThat(result).isEqualTo(GroupDataGuard.StartCheck.GROUP_DATA_PURGED)
            assertThat(wiped).isEqualTo(1)
            assertThat(store.groups()).isEmpty()
            assertThat(store.hasFriendData()).isFalse()
            val d = graph.db.openHelper.readableDatabase
            for (t in GroupDataGuard.GROUP_TABLES + GroupDataGuard.FRIEND_TABLES) d.query("SELECT COUNT(*) FROM $t").use { it.moveToFirst(); assertThat(it.getInt(0)).isEqualTo(0) }
            // the user's own session stays, without its link to the vanished outing
            d.query("SELECT COUNT(*), COUNT(groupOutingId) FROM sessions").use { it.moveToFirst(); assertThat(it.getInt(0) to it.getInt(1)).isEqualTo(1 to 0) }
            assertThat(dirs.keysDir.exists()).isFalse(); assertThat(dirs.blobsDir.exists()).isFalse()
        } finally { graph.close() }
    }

    @Test fun friendsCellsAloneCountAsGroupData() = runBlocking<Unit> {
        val graph = TestGraph()
        try {
            val store = RoomGroupStore(graph.db, GroupKeyFiles(dirs.keysDir, AesGcmCipher({ softwareKey() })))
            assertThat(store.hasFriendData()).isFalse()
            graph.db.coverageDao().insertRemote(listOf(app.fieldtick.data.db.CoverageRemoteRow("b".repeat(32), 1, 2)))
            assertThat(store.hasFriendData()).isTrue()
            var purged = 0
            val r = GroupDataGuard.checkOnStart({ store.groups().isNotEmpty() || store.hasFriendData() }, { GroupDataGuard.IdentityPresence.ABSENT }, { false }, { purged++; store.wipeAll() }, GroupIdentityWiper.None)
            assertThat(r).isEqualTo(GroupDataGuard.StartCheck.GROUP_DATA_PURGED)
            assertThat(purged).isEqualTo(1); assertThat(store.hasFriendData()).isFalse()
        } finally { graph.close() }
    }

    @Test fun startCheckNeverDeletesWhenTheKeystoreCannotBeAskedAndKeepsAWorkingInstall() = runBlocking<Unit> {
        var purged = 0; var wiped = 0
        val wiper = GroupIdentityWiper { wiped++ }
        suspend fun check(data: Boolean, id: GroupDataGuard.IdentityPresence) = GroupDataGuard.checkOnStart({ data }, { id }, { false }, { purged++ }, wiper)
        assertThat(check(true, GroupDataGuard.IdentityPresence.UNKNOWN)).isEqualTo(GroupDataGuard.StartCheck.NOTHING)
        assertThat(check(false, GroupDataGuard.IdentityPresence.UNKNOWN)).isEqualTo(GroupDataGuard.StartCheck.NOTHING)
        assertThat(check(true, GroupDataGuard.IdentityPresence.PRESENT)).isEqualTo(GroupDataGuard.StartCheck.NOTHING)
        assertThat(check(false, GroupDataGuard.IdentityPresence.ABSENT)).isEqualTo(GroupDataGuard.StartCheck.NOTHING)
        assertThat(purged to wiped).isEqualTo(0 to 0)
        // a cleared database with an identity left over: the identity goes (its seq counters are gone), nothing else
        assertThat(check(false, GroupDataGuard.IdentityPresence.PRESENT)).isEqualTo(GroupDataGuard.StartCheck.IDENTITY_WIPED)
        assertThat(purged to wiped).isEqualTo(0 to 1)
    }

    @Test fun startCheckMustRunBeforeTheIdentityIsLoaded() = runBlocking<Unit> {
        // C5: the check may delete the identity; a holder that already cached keys would keep signing with a deleted key.
        val h = holder()
        var purged = 0
        suspend fun check() = GroupDataGuard.checkOnStart({ true }, { GroupDataGuard.IdentityPresence.ABSENT }, { h.loaded }, { purged++ }, { h.wipe() })
        assertThat(h.loaded).isFalse()
        assertThat(check()).isEqualTo(GroupDataGuard.StartCheck.GROUP_DATA_PURGED)
        h.keys()
        assertThat(h.loaded).isTrue()
        val e = runCatching { check() }.exceptionOrNull()
        assertThat(e).isInstanceOf(IllegalStateException::class.java)
        assertThat(purged).isEqualTo(1) // the refused check deleted nothing
        h.wipe()
        assertThat(h.loaded).isFalse()
    }

    @Test fun anIdentityAccessWaitsForTheStartCheck() = runBlocking<Unit> {
        // The app gates every identity access on the check (createGroupCrypto's beforeIdentity): the check sees "no identity"
        // even when something asks for the identity while it runs, so it can never be fooled by an identity created meanwhile.
        val h = holder()
        val gate = java.util.concurrent.CountDownLatch(1)
        val crypto = createGroupCrypto(ctx, h) { gate.await(10, java.util.concurrent.TimeUnit.SECONDS) }
        val early = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async { crypto.identity() }
        kotlinx.coroutines.delay(200)
        assertThat(h.loaded).isFalse()
        val r = GroupDataGuard.checkOnStart({ true }, { if (h.exists()) GroupDataGuard.IdentityPresence.PRESENT else GroupDataGuard.IdentityPresence.ABSENT }, { h.loaded }, {}, { h.wipe() })
        assertThat(r).isEqualTo(GroupDataGuard.StartCheck.GROUP_DATA_PURGED)
        gate.countDown()
        assertThat(early.await().signPub).hasLength(65)
        assertThat(h.loaded).isTrue()
    }

    @Test fun keptFindOriginsWithTheOwnerArePseudonymisedWithoutTheMemberId() = runBlocking<Unit> {
        val graph = TestGraph(db = FieldTickDatabase.build(ctx, name = "guard-origin.db"))
        fill(graph)
        val owner = "d".repeat(32)
        graph.db.findDao().insert(app.fieldtick.data.db.Find(uuid = "kept-1", wallMs = 1, name = "Kept", originTripUuid = "group:${o.hex}:$owner", originLabel = "Walk · Jana"))
        graph.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        val copy = File(ctx.cacheDir, "guard-origin-copy.db").also { it.delete() }
        ctx.getDatabasePath("guard-origin.db").copyTo(copy)
        graph.close()
        GroupDataGuard.purgeDatabaseFile(copy)
        val d = SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val origin = d.rawQuery("SELECT originTripUuid FROM finds WHERE uuid = 'kept-1'", null).use { it.moveToFirst(); it.getString(0) }
            assertThat(origin).isEqualTo("group:" + app.fieldtick.model.board.ArchiveKeys.outing(o.hex))
        } finally { d.close() }
        assertThat(copy.readBytes().toString(Charsets.ISO_8859_1)).doesNotContain(owner)
        copy.delete()
    }

    @Test fun wipeIfIdentityLostOnlyWhenGroupsAreGoneButIdentityRemains() = runBlocking<Unit> {
        val graph = TestGraph()
        try {
            val store = RoomGroupStore(graph.db, GroupKeyFiles(dirs.keysDir, AesGcmCipher({ softwareKey() })))
            var wiped = 0
            val wiper = GroupIdentityWiper { wiped++ }
            assertThat(GroupDataGuard.wipeIfIdentityLost(store, { false }, wiper)).isFalse()
            assertThat(GroupDataGuard.wipeIfIdentityLost(store, { true }, wiper)).isTrue()
            store.saveGroup(Group(g, "G", me, me, 0, 1))
            assertThat(GroupDataGuard.wipeIfIdentityLost(store, { true }, wiper)).isFalse()
            assertThat(wiped).isEqualTo(1)
        } finally { graph.close() }
    }
}
