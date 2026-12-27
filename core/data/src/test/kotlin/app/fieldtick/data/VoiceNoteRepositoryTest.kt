package app.fieldtick.data

import app.fieldtick.data.db.Find
import app.fieldtick.data.db.VoiceNote
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class VoiceNoteRepositoryTest {
    private val g = TestGraph()
    private val voice = VoiceNoteRepository(g.db, g.files, Dispatchers.IO) { g.now }

    @After fun tearDown() = g.close()

    private fun audio(bytes: Int = 400): File = g.files.newVoiceNoteFile().also { it.writeBytes(ByteArray(bytes) { i -> i.toByte() }) }

    @Test fun addsAndListsSeveralNotesPerFindInOrder() = runBlocking<Unit> {
        val find = g.finds.create(Find(wallMs = T0, name = "rock"))
        val a = voice.add(find, audio(), 5_000, createdAtMs = T0 + 2)!!
        val b = voice.add(find, audio(), 12_000, createdAtMs = T0 + 1)!!
        assertThat(voice.list(find).map { it.id }).containsExactly(b.id, a.id).inOrder()
        assertThat(voice.observe(find).first().map { it.durationMs }).containsExactly(12_000L, 5_000L).inOrder()
        assertThat(voice.file(a)!!.readBytes()).hasLength(400)
    }

    @Test fun addToAMissingFindOrWithAnEmptyFileDropsTheFile() = runBlocking<Unit> {
        val find = g.finds.create(Find(wallMs = T0))
        val orphan = audio()
        assertThat(voice.add(find + 99, orphan, 1_000)).isNull()
        assertThat(orphan.exists()).isFalse()
        val empty = g.files.newVoiceNoteFile().also { it.writeBytes(ByteArray(0)) }
        assertThat(voice.add(find, empty, 1_000)).isNull()
        assertThat(empty.exists()).isFalse()
    }

    @Test fun refusesAFileOutsideTheVoiceDirectory() = runBlocking<Unit> {
        val find = g.finds.create(Find(wallMs = T0))
        val stray = File(g.files.photosDir.apply { mkdirs() }, "x.m4a").apply { writeBytes(byteArrayOf(1)) }
        val e = runCatching { voice.add(find, stray, 1_000) }.exceptionOrNull()
        assertThat(e).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test fun renameAndDeleteRemoveTheFile() = runBlocking<Unit> {
        val find = g.finds.create(Find(wallMs = T0))
        val note = voice.add(find, audio(), 3_000)!!
        assertThat(voice.rename(note.id, "  Yellow stain  ")).isTrue()
        assertThat(voice.list(find).single().label).isEqualTo("Yellow stain")
        val file = voice.file(note)!!
        assertThat(voice.delete(note.id)).isTrue()
        assertThat(file.exists()).isFalse()
        assertThat(voice.list(find)).isEmpty()
        assertThat(voice.delete(note.id)).isFalse()
    }

    @Test fun deletingAFindDeletesItsNotesAndFiles() = runBlocking<Unit> {
        val find = g.finds.create(Find(wallMs = T0))
        val other = g.finds.create(Find(wallMs = T0 + 1))
        val mine = voice.add(find, audio(), 3_000)!!
        val theirs = voice.add(other, audio(), 3_000)!!
        val mineFile = voice.file(mine)!!
        assertThat(g.finds.delete(find)).isTrue()
        assertThat(mineFile.exists()).isFalse()
        assertThat(g.db.voiceNoteDao().get(mine.id)).isNull()
        assertThat(voice.file(theirs)!!.exists()).isTrue()
    }

    @Test fun deletingASessionWithItsFindsDeletesTheNotes() = runBlocking<Unit> {
        val rec = g.sessions.startSession("RC-110-1", "RC-110", "4.15", name = "Walk")
        rec.append(sample(0.0), fix(0.0))
        rec.finish()
        val find = g.finds.create(Find(sessionId = rec.sessionId, wallMs = T0))
        val note = voice.add(find, audio(), 3_000)!!
        val file = voice.file(note)!!
        assertThat(g.sessions.delete(rec.sessionId, deleteFinds = true)).isTrue()
        assertThat(file.exists()).isFalse()
        assertThat(g.db.voiceNoteDao().count()).isEqualTo(0)
    }

    @Test fun keepingFindsOnSessionDeleteKeepsTheirNotes() = runBlocking<Unit> {
        val rec = g.sessions.startSession("RC-110-1", "RC-110", "4.15", name = "Walk")
        rec.append(sample(0.0), fix(0.0))
        rec.finish()
        val find = g.finds.create(Find(sessionId = rec.sessionId, wallMs = T0))
        val note = voice.add(find, audio(), 3_000)!!
        assertThat(g.sessions.delete(rec.sessionId, deleteFinds = false)).isTrue()
        assertThat(voice.file(note)!!.exists()).isTrue()
    }

    @Test fun orphanCleanupKeepsReferencedAndRecentFilesOnly() = runBlocking<Unit> {
        val find = g.finds.create(Find(wallMs = T0))
        val kept = voice.add(find, audio(), 3_000)!!
        val oldStray = audio().also { it.setLastModified(1_000) }
        val oldPart = File(g.files.voiceNotesDir, "half.m4a.part").apply { writeBytes(byteArrayOf(1)); setLastModified(1_000) }
        val freshStray = audio()
        g.finds.cleanupOrphanPhotos()
        assertThat(oldStray.exists()).isFalse()
        assertThat(oldPart.exists()).isFalse()
        assertThat(freshStray.exists()).isTrue()
        assertThat(voice.file(kept)!!.exists()).isTrue()
    }

    @Test fun tripImportAttachesNotesToNewFindsOnly() = runBlocking<Unit> {
        val trips = TripRepository(g.db, g.sessions, Dispatchers.IO)
        val tripUuid = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
        val f1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        fun data(file: File) = TripFindData(
            Find(uuid = f1, wallMs = T0, name = "rock", originTripUuid = tripUuid, originLabel = "Trip"),
            sessionUuid = null, spectrumUuid = null,
            voiceNotes = listOf(VoiceNote(findId = 0, fileName = file.name, durationMs = 7_000, createdAtWallMs = T0, label = "from a friend")),
        )
        val first = audio()
        val out = trips.import(tripUuid, emptyList(), listOf(data(first)), emptyList())
        assertThat(out.findsAdded).isEqualTo(1)
        assertThat(out.usedVoiceNames).containsExactly(first.name)
        val id = out.firstFindId!!
        assertThat(voice.list(id).map { it.label }).containsExactly("from a friend")
        // The same trip again skips the find and attaches nothing.
        val second = audio()
        val again = trips.import(tripUuid, emptyList(), listOf(data(second)), emptyList())
        assertThat(again.findsSkipped).isEqualTo(1)
        assertThat(again.usedVoiceNames).isEmpty()
        assertThat(voice.list(id)).hasSize(1)
    }
}
