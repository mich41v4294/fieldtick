package app.fieldtick.data

import androidx.room.withTransaction
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.storage.FileStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

/** Leaderboard orderings for finds. Nulls (no ratio / no rock measurement) sort last. */
enum class FindSort { NEWEST, PEAK_DOSE, RATIO, SCORE }

/** Finds (marked hotspots) and their photos. */
class FindRepository internal constructor(
    private val db: FieldTickDatabase,
    private val files: FileStore,
    private val io: CoroutineDispatcher,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.findDao()

    fun observeFinds(sort: FindSort = FindSort.NEWEST): Flow<List<FindWithRock>> = when (sort) {
        FindSort.NEWEST -> dao.observeNewest()
        FindSort.PEAK_DOSE -> dao.observeByPeakDose()
        FindSort.RATIO -> dao.observeByRatio()
        FindSort.SCORE -> dao.observeByScore()
    }

    fun observeFind(id: Long): Flow<FindWithRock?> = dao.observeWithRock(id)
    fun observeSessionFinds(sessionId: Long): Flow<List<FindWithRock>> = dao.observeForSession(sessionId)
    suspend fun get(id: Long): Find? = withContext(io) { dao.get(id) }

    /** Inserts a find and returns its id. Photo names in [Find.photoPaths] must already exist in the photo dir. */
    suspend fun create(find: Find): Long = withContext(io) { dao.insert(find.copy(id = 0)) }

    suspend fun update(find: Find) = withContext(io) { dao.update(find) }

    suspend fun rename(id: Long, name: String, note: String) = modify(id) { it.copy(name = name, note = note) }
    suspend fun setPrivate(id: Long, isPrivate: Boolean) = modify(id) { it.copy(isPrivate = isPrivate) }
    suspend fun markShared(id: Long, at: Long = nowWallMs()) = modify(id) { it.copy(sharedAt = at) }

    /** Appends a photo (a file created via [FileStore.newPhotoFile]) to the find. */
    suspend fun addPhoto(id: Long, photo: File): Boolean {
        require(photo.parentFile?.canonicalFile == files.photosDir.canonicalFile) { "Photo must live in ${files.photosDir}" }
        return modify(id) { if (photo.name in it.photoPaths) it else it.copy(photoPaths = it.photoPaths + photo.name) }
    }

    /** Removes a photo from the find and deletes the file. */
    suspend fun removePhoto(id: Long, photoName: String): Boolean {
        val changed = modify(id) { it.copy(photoPaths = it.photoPaths - photoName) }
        if (changed) withContext(io) { files.deletePhotos(listOf(photoName)) }
        return changed
    }

    /** Absolute files of the find's photos (only those that exist). */
    fun photoFiles(find: Find): List<File> =
        find.photoPaths.filter(FileStore::isSafeName).map(files::photoFile).filter { it.exists() }

    /**
     * Deletes a find **together with** its photos, its rock measurement(s) and its spectra
     * (those are part of the find). Returns false if it did not exist.
     */
    suspend fun delete(id: Long): Boolean {
        val photos = withContext(io) {
            db.withTransaction { dao.get(id)?.let { deleteFindRows(db, it) } }
        } ?: return false
        withContext(io) { files.deletePhotos(photos) }
        return true
    }

    /** Deletes photo files no find references (e.g. a cancelled camera capture). */
    suspend fun cleanupOrphanPhotos(): Int = withContext(io) {
        val referenced = dao.allPhotoPaths().flatMapTo(HashSet()) { it.split('\n') }
        files.deleteOrphanPhotos(referenced)
    }

    private suspend fun modify(id: Long, change: (Find) -> Find): Boolean = withContext(io) {
        db.withTransaction {
            val f = dao.get(id) ?: return@withTransaction false
            val n = change(f)
            if (n != f) dao.update(n)
            true
        }
    }

    internal companion object {
        /** Deletes the find row and its linked rows; must run inside a transaction. Returns photo names to delete. */
        suspend fun deleteFindRows(db: FieldTickDatabase, find: Find): List<String> {
            val rocks = db.rockDao()
            val spectra = db.spectrumDao()
            rocks.deleteForFind(find.id)
            // Linked rows owned by another find (re-attached) survive; unowned ones belong to this find.
            find.rockMeasurementId?.let { id ->
                val r = rocks.get(id)
                if (r != null && (r.findId == null || r.findId == find.id)) rocks.delete(id)
            }
            spectra.idsForFind(find.id).forEach { spectra.delete(it) }
            find.spectrumId?.let { id ->
                val sp = spectra.findIdOf(id)
                if (sp == null || sp == find.id) spectra.delete(id)
            }
            db.findDao().delete(find.id)
            return find.photoPaths
        }
    }
}
