package app.fieldtick.data

import androidx.room.withTransaction
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.VoiceNote
import app.fieldtick.data.storage.FileStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Voice notes on finds: Room rows plus the audio files in [FileStore.voiceNotesDir]. Files never leave the app's
 * private storage except through a backup or a trip the user chose to share with voice notes.
 */
class VoiceNoteRepository internal constructor(
    private val db: FieldTickDatabase,
    private val files: FileStore,
    private val io: CoroutineDispatcher,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.voiceNoteDao()

    fun observe(findId: Long): Flow<List<VoiceNote>> = dao.observeForFind(findId)

    suspend fun list(findId: Long): List<VoiceNote> = withContext(io) { dao.forFind(findId) }

    /** The audio file of [note], or null when the name is unsafe or the file is gone. */
    fun file(note: VoiceNote): File? =
        note.fileName.takeIf(FileStore::isSafeName)?.let(files::voiceNoteFile)?.takeIf { it.isFile }

    /**
     * Attaches a finished recording ([audio], created with [FileStore.newVoiceNoteFile]) to find [findId].
     * Returns the new note, or null (and deletes [audio]) when the find no longer exists or the file is empty.
     */
    suspend fun add(findId: Long, audio: File, durationMs: Long, createdAtMs: Long = nowWallMs(), label: String = ""): VoiceNote? =
        withContext(io) {
            require(audio.parentFile?.canonicalFile == files.voiceNotesDir.canonicalFile) { "Voice note must live in ${files.voiceNotesDir}" }
            if (!audio.isFile || audio.length() == 0L) {
                audio.delete()
                return@withContext null
            }
            val inserted = db.withTransaction {
                if (db.findDao().get(findId) == null) return@withTransaction null
                val note = VoiceNote(findId = findId, fileName = audio.name, durationMs = durationMs.coerceAtLeast(0), createdAtWallMs = createdAtMs, label = label.trim().take(MAX_LABEL))
                note.copy(id = dao.insert(note))
            }
            if (inserted == null) audio.delete()
            inserted
        }

    /** Adds a note by UUID (trip import). The caller already skipped known UUIDs. */
    suspend fun addAll(notes: List<VoiceNote>) = withContext(io) { db.withTransaction { notes.forEach { dao.insert(it.copy(id = 0)) } } }

    suspend fun rename(id: Long, label: String): Boolean = withContext(io) { dao.setLabel(id, label.trim().take(MAX_LABEL)) > 0 }

    /** Deletes the note and its audio file. False when it did not exist. */
    suspend fun delete(id: Long): Boolean = withContext(io) {
        val note = db.withTransaction { dao.get(id)?.also { dao.delete(id) } } ?: return@withContext false
        files.deleteVoiceNotes(listOf(note.fileName))
        true
    }

    internal companion object {
        const val MAX_LABEL = 80
    }
}
