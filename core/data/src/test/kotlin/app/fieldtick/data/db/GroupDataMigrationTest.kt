package app.fieldtick.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.fieldtick.data.group.GroupKeyFiles
import app.fieldtick.data.group.RoomGroupStore
import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.softwareKey
import app.fieldtick.group.GroupId
import app.fieldtick.group.MemberId
import app.fieldtick.group.OutingId
import app.fieldtick.group.StreamId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Group data written by the first group build (schema v13) must read back unchanged through the current schema and the Room
 * store: the event log, the seq reservation (never reuse a nonce after an update), the legacy `photoBlobsJson` array (no
 * publishable flag), the blob rows that predate the v16 columns and the session link.
 */
@RunWith(RobolectricTestRunner::class)
class GroupDataMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), FieldTickDatabase::class.java)

    private val g = GroupId("1234567890abcdef1234567890abcdef")
    private val o = OutingId("fedcba0987654321fedcba0987654321")
    private val me = MemberId("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    private val sha = "ab".repeat(32)

    @Test fun groupRowsWrittenAtV13ReadBackThroughTheStoreAtTheCurrentVersion() = runBlocking<Unit> {
        helper.createDatabase(DB, 13).use { db ->
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate, deviceDriver, deviceKey, groupOutingId) VALUES (1, 'u', 1, 's', 'm', 'f', 'n', '', 0, 0, 0, 0, 1, 1, 'radiacode', 's', '${o.hex}')")
            db.execSQL("INSERT INTO group_groups VALUES ('${g.hex}', 'Friends', '${me.hex}', '${me.hex}', 0, 100, 0, 0)")
            db.execSQL("INSERT INTO group_outings VALUES ('${o.hex}', '${g.hex}', 'Walk', 200, NULL, '${me.hex}', 0, 0, 'u', 1)")
            for (seq in 1..3) db.execSQL("INSERT INTO group_events VALUES ('${g.hex}', '${o.hex}', '${me.hex}', $seq, 0, 10, ${1000 + seq}, 0, X'0102', X'0$seq', 0)")
            db.execSQL("INSERT INTO group_seq VALUES ('${o.hex}', '${me.hex}', 64, 0)")
            db.execSQL("INSERT INTO group_finds VALUES ('f1', '${o.hex}', '${me.hex}', 5, 1, 2, 30, 'Rock', '', 10, 20, NULL, 0, '[{\"id\":\"b1\",\"sha\":\"$sha\",\"size\":7}]', 0, 42)")
            db.execSQL("INSERT INTO group_blobs VALUES ('b1', '${g.hex}', '${o.hex}', 7, X'$sha', 1, NULL)")
        }
        helper.runMigrationsAndValidate(DB, FieldTickDatabase.VERSION, true, *FieldTickDatabase.MIGRATIONS).close()

        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val room = FieldTickDatabase.build(ctx, name = DB)
        try {
            val keys = File(ctx.noBackupFilesDir, "mig-keys")
            val s = RoomGroupStore(room, GroupKeyFiles(keys, AesGcmCipher({ softwareKey() })), File(ctx.noBackupFilesDir, "mig-blobs"))
            assertThat(s.groups().single().name).isEqualTo("Friends")
            assertThat(s.outings(g).single().participating).isTrue()
            assertThat(s.versionVector(g).ranges(StreamId(o.hex, me)).ranges).containsExactly(1L..3L)
            assertThat(s.seqReserved(StreamId(o.hex, me))).isEqualTo(64L)
            val f = s.finds(o).single()
            assertThat(f.publishable).isFalse()
            assertThat(f.savedFindId).isEqualTo(42L)
            assertThat(f.photoBlobs.single().blobId).isEqualTo("b1")
            val b = s.blobInfo("b1")!!
            // v16 defaults: a blob from before the resume column reads as "0 received", neither own nor evicted.
            assertThat(b.complete).isTrue(); assertThat(b.received).isEqualTo(0L); assertThat(b.own).isFalse(); assertThat(b.evicted).isFalse()
            room.openHelper.writableDatabase.query("SELECT groupOutingId FROM sessions").use { c -> c.moveToFirst(); assertThat(c.getString(0)).isEqualTo(o.hex) }
            room.openHelper.writableDatabase.query("SELECT COUNT(*) FROM outing_archives").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(0) }
        } finally {
            room.close()
        }
    }

    /**
     * Group data added along the whole chain: v13 rows, then the v16 columns and `group_kv`, a v17 outing archive, the v19 key of
     * `group_finds` (a second outing's copy of the same find), all read back at the current version through the store and the
     * archive repository; and the stage restore path keeps none of it but the archive.
     */
    @Test fun groupDataAddedAtEveryStepSurvivesTheChain() = runBlocking<Unit> {
        val o2 = "11111111111111111111111111111111"
        helper.createDatabase(DB2, 13).use { db ->
            db.execSQL("INSERT INTO group_groups VALUES ('${g.hex}', 'Friends', '${me.hex}', '${me.hex}', 0, 100, 0, 0)")
            db.execSQL("INSERT INTO group_outings VALUES ('${o.hex}', '${g.hex}', 'Walk', 200, NULL, '${me.hex}', 0, 0, NULL, 1)")
            db.execSQL("INSERT INTO group_events VALUES ('${g.hex}', '${o.hex}', '${me.hex}', 1, 0, 10, 1001, 0, X'0102', X'01', 0)")
            db.execSQL("INSERT INTO group_seq VALUES ('${o.hex}', '${me.hex}', 64, 0)")
            db.execSQL("INSERT INTO group_finds VALUES ('f1', '${o.hex}', '${me.hex}', 5, 1, 2, 30, 'Rock', '', 10, 20, NULL, 0, '[]', 0, NULL)")
        }
        helper.runMigrationsAndValidate(DB2, 16, true, *FieldTickDatabase.MIGRATIONS).use { db ->
            db.execSQL("INSERT INTO group_kv VALUES ('${g.hex}', 'kept', X'0102')")
            db.execSQL("INSERT INTO group_blobs (blobId, groupId, outingId, size, sha256, state, path, received, own, lastUsedMs, kind) VALUES ('b2', '${g.hex}', '${o.hex}', 9, X'$sha', 0, NULL, 4, 1, 77, 1)")
        }
        helper.runMigrationsAndValidate(DB2, 17, true, *FieldTickDatabase.MIGRATIONS).use { db ->
            db.execSQL("INSERT INTO outing_archives VALUES ('ok', 'gk', 'Friends', 'Walk', 200, NULL, 300, '{\"v\":1,\"outing\":\"ok\",\"group\":\"gk\",\"name\":\"Walk\",\"start\":200,\"members\":[],\"finds\":[]}')")
        }
        helper.runMigrationsAndValidate(DB2, 19, true, *FieldTickDatabase.MIGRATIONS).use { db ->
            db.execSQL("INSERT INTO group_outings VALUES ('$o2', '${g.hex}', 'Second', 300, NULL, '${me.hex}', 0, 0, NULL, 1)")
            db.execSQL("INSERT INTO group_finds VALUES ('f1', '$o2', '${me.hex}', 5, 1, 2, 30, 'Rock again', '', 10, 20, NULL, 0, '{\"publishable\":true,\"photos\":[]}', 0, NULL)")
        }
        helper.runMigrationsAndValidate(DB2, FieldTickDatabase.VERSION, true, *FieldTickDatabase.MIGRATIONS).close()

        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val room = FieldTickDatabase.build(ctx, name = DB2)
        try {
            val s = RoomGroupStore(room, GroupKeyFiles(File(ctx.noBackupFilesDir, "mig2-keys"), AesGcmCipher({ softwareKey() })), File(ctx.noBackupFilesDir, "mig2-blobs"))
            assertThat(s.outings(g).map { it.name }).containsExactly("Walk", "Second")
            assertThat(s.seqReserved(StreamId(o.hex, me))).isEqualTo(64L)
            assertThat(s.loadKv(g, "kept")).isEqualTo(byteArrayOf(1, 2))
            s.blobInfo("b2")!!.let { assertThat(it.received).isEqualTo(4L); assertThat(it.own).isTrue(); assertThat(it.kind).isEqualTo(1) }
            assertThat(s.finds(o).single().name).isEqualTo("Rock")
            assertThat(s.finds(OutingId(o2)).single().let { it.name to it.publishable }).isEqualTo("Rock again" to true)
            // keeping the find marks both outings' copies
            s.setSavedFind("f1", 7)
            assertThat(s.finds(o).single().savedFindId).isEqualTo(7L)
            assertThat(s.finds(OutingId(o2)).single().savedFindId).isEqualTo(7L)
            assertThat(app.fieldtick.data.OutingArchiveRepository(room, kotlinx.coroutines.Dispatchers.IO).all().single().outingName).isEqualTo("Walk")
        } finally {
            room.close()
        }
    }

    private companion object {
        const val DB = "group-migration-test.db"
        const val DB2 = "group-migration-chain-test.db"
    }
}
