package app.fieldtick.data.group

import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.softwareKey
import app.fieldtick.group.GroupStore
import app.fieldtick.group.GroupStoreContract
import app.fieldtick.group.TrackPoint
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** The Room store must behave exactly like the in-memory reference ([GroupStoreContract]). */
@RunWith(RobolectricTestRunner::class)
class RoomGroupStoreTest : GroupStoreContract() {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val open = mutableListOf<FieldTickDatabase>()
    private val key = softwareKey()
    private val dir = File(ctx.noBackupFilesDir, "group-keys-test-${System.nanoTime()}")

    override fun newStore(): GroupStore {
        val db = FieldTickDatabase.inMemory(ctx).also { open += it }
        return RoomGroupStore(db, GroupKeyFiles(dir, AesGcmCipher({ key })), File(ctx.noBackupFilesDir, "group-blobs-test"))
    }

    @After fun tearDown() { open.forEach { it.close() }; dir.deleteRecursively() }

    @Test fun aFindRowWrittenBeforeThePublishableFlagReadsAsNotPublishable() = runBlocking<Unit> {
        val db = FieldTickDatabase.inMemory(ctx).also { open += it }
        val s = RoomGroupStore(db, GroupKeyFiles(dir, AesGcmCipher({ key })), File(ctx.noBackupFilesDir, "group-blobs-test"))
        val sha = "ab".repeat(32)
        db.groupDao().putFind(
            app.fieldtick.data.db.GroupFindRow(
                "f-old", outing.hex, alice.hex, 5, 1, 2, 30, "A", "", 10, 20, null, 0,
                """[{"id":"b1","sha":"$sha","size":7}]""", false, null,
            ),
        )
        val f = s.finds(outing).single()
        assertThat(f.publishable).isFalse()
        assertThat(f.photoBlobs.single().blobId).isEqualTo("b1")
        // A damaged value never makes a find publishable.
        db.groupDao().putFind(app.fieldtick.data.db.GroupFindRow("f-bad", outing.hex, alice.hex, 5, 1, 2, 30, "A", "", 10, 20, null, 0, "{publishable", false, null))
        assertThat(s.finds(outing).first { it.findUuid == "f-bad" }.publishable).isFalse()
    }

    @Test fun observeTrackEmitsOnEveryChange() = runBlocking<Unit> {
        val s = newStore()
        fun pts(vararg seq: Long) = seq.map { TrackPoint(alice, it, it * 1000, 1, 2, 3) }
        assertThat(s.observeTrack(outing, alice).first()).isEmpty()
        val seen = mutableListOf<Int>()
        val job = launch(Dispatchers.IO) { s.observeTrack(outing, alice).collect { seen += it.size } }
        delay(300)
        s.putTrackPoints(outing, pts(1, 2))
        delay(300)
        s.putTrackPoints(outing, pts(3))
        delay(300)
        job.cancel()
        assertThat(seen).containsAtLeast(0, 2, 3).inOrder()
    }

    @Test fun versionVectorOfLargeLogIsComputedFromKeysOnly() = runBlocking<Unit> {
        val s = newStore()
        for (i in 1L..300L) if (i % 100 != 0L) s.putEnvelope(env(outing.hex, alice, i))
        assertThat(s.versionVector(g).ranges(ostream).ranges).containsExactly(1L..99L, 101L..199L, 201L..299L).inOrder()
        // 300 envelopes of 40 bytes page through the 32-row pages
        assertThat(s.envelopes(ostream, 1, 1000, 1000)).hasSize(297)
    }

    @Test fun keyFilesAreEncryptedAndPerScope() = runBlocking<Unit> {
        val s = newStore()
        s.saveKey(g, g.hex, 0, ByteArray(32) { 7 })
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        assertThat(files).hasSize(1)
        assertThat(String(files.single().readBytes(), Charsets.ISO_8859_1)).doesNotContain(String(ByteArray(32) { 7 }, Charsets.ISO_8859_1))
        assertThat(files.single().parentFile!!.name).isEqualTo(g.hex)
    }

    @Test fun databaseBuiltByBuildRunsWithSynchronousFull() {
        val db = FieldTickDatabase.build(ctx, name = "sync-test.db")
        try {
            db.openHelper.writableDatabase.query("PRAGMA synchronous").use { c ->
                c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(2)
            }
        } finally { db.close() }
    }
}
