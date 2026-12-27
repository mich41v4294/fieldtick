package app.fieldtick.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.Query
import androidx.room.withTransaction
import app.fieldtick.data.storage.FileStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * A persisted, format-neutral custom map layer. The original GPX bytes are kept **as a file** (see
 * [fileName]) so no extension or metadata is lost when the layer is rendered again; Room stores only
 * metadata. [contentHash] is the import dedupe key.
 *
 * Why not a BLOB (DB v5 did): Android's SQLite cursors are backed by a CursorWindow of about 2 MiB, so a
 * row holding a larger BLOB cannot be read (`SQLiteBlobTooBigException`) - a 38 MB layer imported fine and
 * then never loaded. Since v6 the payload lives in `filesDir/map-layers/` and every query selects only
 * [CustomMapLayerInfo] columns, never [legacyXml].
 *
 * [fileName] is blank when the payload is not available - a v5 -> v6 migration step that could not move
 * the BLOB out (the bytes then stay in [legacyXml] so nothing is lost) - and the layer is shown as failed
 * instead of breaking the others.
 */
@Entity(
    tableName = "custom_map_layers",
    indices = [Index("contentHash"), Index("createdAtWallMs")],
)
data class CustomMapLayerRecord(
    @androidx.room.PrimaryKey(autoGenerate = true) val id: Long = 0,
    val contentHash: String,
    val name: String,
    val sourceLabel: String = "",
    /** Plain file name inside the map-layers directory; blank = payload unavailable. */
    val fileName: String = "",
    val sizeBytes: Long = 0,
    val createdAtWallMs: Long,
    val visible: Boolean = true,
    /** Only set for rows a migration could not move to a file; never read through a cursor. */
    val legacyXml: ByteArray? = null,
)

/** Row projection without the (possibly huge) legacy payload column. */
data class CustomMapLayerInfo(
    val id: Long,
    val contentHash: String,
    val name: String,
    val sourceLabel: String,
    val fileName: String,
    val sizeBytes: Long,
    val createdAtWallMs: Long,
    val visible: Boolean,
) {
    val hasFile: Boolean get() = fileName.isNotBlank()
}

@Dao
interface CustomMapLayerDao {
    @Insert suspend fun insert(row: CustomMapLayerRecord): Long

    @Query("SELECT id, contentHash, name, sourceLabel, fileName, sizeBytes, createdAtWallMs, visible FROM custom_map_layers WHERE contentHash = :hash LIMIT 1")
    suspend fun findByHash(hash: String): CustomMapLayerInfo?

    @Query("SELECT id FROM custom_map_layers WHERE contentHash = :hash LIMIT 1")
    suspend fun findIdByHash(hash: String): Long?

    @Query("SELECT id, contentHash, name, sourceLabel, fileName, sizeBytes, createdAtWallMs, visible FROM custom_map_layers ORDER BY createdAtWallMs DESC, id DESC")
    fun observeAll(): Flow<List<CustomMapLayerInfo>>

    @Query("SELECT id, contentHash, name, sourceLabel, fileName, sizeBytes, createdAtWallMs, visible FROM custom_map_layers ORDER BY createdAtWallMs DESC, id DESC")
    suspend fun all(): List<CustomMapLayerInfo>

    @Query("SELECT id, contentHash, name, sourceLabel, fileName, sizeBytes, createdAtWallMs, visible FROM custom_map_layers WHERE id = :id")
    suspend fun get(id: Long): CustomMapLayerInfo?

    @Query("SELECT fileName FROM custom_map_layers WHERE fileName != ''")
    suspend fun referencedFiles(): List<String>

    @Query("UPDATE custom_map_layers SET visible = :visible WHERE id = :id")
    suspend fun setVisible(id: Long, visible: Boolean): Int

    @Query("DELETE FROM custom_map_layers WHERE id = :id")
    suspend fun delete(id: Long): Int
}

/** Per-layer options kept in the `<payload>.opts` sidecar. */
data class LayerOptions(val importAreas: Boolean = true, val showAreas: Boolean = true)

/**
 * Transactional persistence for user-created geographic layers, independent of detector sessions.
 * Payload files live in [layersDir]; the database row is the source of truth for which files are live.
 */
class CustomMapLayerRepository internal constructor(
    private val db: FieldTickDatabase,
    private val io: kotlinx.coroutines.CoroutineDispatcher,
    val layersDir: File,
) {
    private val dao = db.customMapLayerDao()

    fun observeAll(): Flow<List<CustomMapLayerInfo>> = dao.observeAll()

    suspend fun all(): List<CustomMapLayerInfo> =
        kotlinx.coroutines.withContext(io) { dao.all() }

    suspend fun findByHash(hash: String): CustomMapLayerInfo? =
        kotlinx.coroutines.withContext(io) { dao.findByHash(hash) }

    /** Id of the layer imported from content with this SHA-256. */
    suspend fun findIdByHash(hash: String): Long? =
        kotlinx.coroutines.withContext(io) { dao.findIdByHash(hash) }

    /** The payload file of [layer], or null when it has none or the stored name is unsafe. */
    fun fileOf(layer: CustomMapLayerInfo): File? =
        layer.fileName.takeIf { it.isNotBlank() && FileStore.isSafeName(it) }?.let { File(layersDir, it) }

    /**
     * Inserts once per content hash unless the user explicitly allows a duplicate layer. The bytes of
     * [source] are copied (streamed, never held in memory) into the layers directory before the row is
     * written; a failure or a duplicate leaves no stray file behind. [row]'s `fileName`/`sizeBytes`/
     * `legacyXml` are ignored.
     */
    suspend fun import(row: CustomMapLayerRecord, source: File, allowDuplicate: Boolean = false, importAreas: Boolean = true): Long =
        kotlinx.coroutines.withContext(io) {
            if (!allowDuplicate) dao.findIdByHash(row.contentHash)?.let { return@withContext it }
            FileStore.ensureDir(layersDir)
            val name = "layer-${UUID.randomUUID()}.gpx"
            val target = File(layersDir, name)
            val part = File(layersDir, "$name.part")
            try {
                source.inputStream().use { input -> part.outputStream().use { input.copyTo(it, 256 * 1024) } }
                if (!part.renameTo(target)) throw IOException("Cannot move layer into place: $target")
                val id = db.withTransaction {
                    val existing = if (allowDuplicate) null else dao.findIdByHash(row.contentHash)
                    existing ?: dao.insert(
                        row.copy(id = 0, fileName = name, sizeBytes = target.length(), legacyXml = null),
                    )
                }
                // Lost a race with a concurrent identical import: the copy is not referenced.
                if (db.customMapLayerDao().get(id)?.fileName != name) target.delete()
                else if (!importAreas) setImportAreas(id, false)
                id
            } catch (e: Throwable) {
                part.delete()
                target.delete()
                throw e
            }
        }

    /** Convenience for small in-memory payloads (tests, generated layers). */
    suspend fun import(row: CustomMapLayerRecord, bytes: ByteArray, allowDuplicate: Boolean = false, importAreas: Boolean = true): Long {
        FileStore.ensureDir(layersDir)
        val tmp = File.createTempFile("layer", ".tmp", layersDir)
        try {
            tmp.writeBytes(bytes)
            return import(row, tmp, allowDuplicate, importAreas)
        } finally {
            tmp.delete()
        }
    }

    suspend fun setVisible(id: Long, visible: Boolean): Boolean = kotlinx.coroutines.withContext(io) {
        dao.setVisible(id, visible) > 0
    }

    private fun optionsFile(payload: File) = File(payload.parentFile, payload.name + OPTIONS_SUFFIX)

    private val optionsVersionFlow = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** Bumped after every change to a layer's options, so the map can re-load layers (Room does not see sidecars). */
    val optionsVersion: kotlinx.coroutines.flow.StateFlow<Int> get() = optionsVersionFlow

    /** Reads the key=value sidecar of [payload]; absent or unreadable = defaults. */
    private fun readOptions(payload: File): LayerOptions {
        val opts = optionsFile(payload).takeIf { it.isFile } ?: return LayerOptions()
        val text = runCatching { opts.readText() }.getOrDefault("")
        var importAreas = true
        var showAreas = true
        for (line in text.lineSequence()) {
            val (k, v) = line.trim().split('=', limit = 2).takeIf { it.size == 2 } ?: continue
            when (k.trim()) {
                // `areas` is the first name of the import option; keep reading it.
                "areas", KEY_IMPORT_AREAS -> if (v.trim() == "false") importAreas = false
                KEY_SHOW_AREAS -> if (v.trim() == "false") showAreas = false
            }
        }
        return LayerOptions(importAreas, showAreas)
    }

    private fun writeOptions(payload: File, options: LayerOptions) {
        val file = optionsFile(payload)
        if (options == LayerOptions()) { file.delete(); return }
        val tmp = File(file.parentFile, file.name + ".part")
        tmp.writeText(
            buildString {
                if (!options.importAreas) append("$KEY_IMPORT_AREAS=false\n")
                if (!options.showAreas) append("$KEY_SHOW_AREAS=false\n")
            },
        )
        if (!tmp.renameTo(file)) { file.delete(); if (!tmp.renameTo(file)) { tmp.delete(); throw IOException("Cannot write $file") } }
    }

    /** Options of [layer]; reads a tiny file, call off the main thread. */
    fun options(layer: CustomMapLayerInfo): LayerOptions = fileOf(layer)?.let(::readOptions) ?: LayerOptions()

    /**
     * Whether closed rings of the layer are imported as areas (polygons). Stored beside the payload as a tiny
     * sidecar file (no schema change, travels with the backup); absent = true.
     */
    fun importAreas(layer: CustomMapLayerInfo): Boolean = options(layer).importAreas

    /** Whether imported areas are drawn on the map (a style switch only; no re-index). */
    fun showAreas(layer: CustomMapLayerInfo): Boolean = options(layer).showAreas

    private val optionsLock = Any()

    private suspend fun updateOptions(id: Long, change: (LayerOptions) -> LayerOptions): Boolean {
        val file = dao.get(id)?.let(::fileOf) ?: return false
        synchronized(optionsLock) { writeOptions(file, change(readOptions(file))) }
        optionsVersionFlow.value += 1
        return true
    }

    /** Changes [importAreas] of layer [id]; the map rebuilds the layer's index on its next load. */
    suspend fun setImportAreas(id: Long, value: Boolean): Boolean = kotlinx.coroutines.withContext(io) {
        updateOptions(id) { it.copy(importAreas = value) }
    }

    /** Shows or hides the imported areas of layer [id] on the map. */
    suspend fun setShowAreas(id: Long, value: Boolean): Boolean = kotlinx.coroutines.withContext(io) {
        updateOptions(id) { it.copy(showAreas = value) }
    }

    /** The options of every layer, re-emitted when a layer is added, removed or its options change. */
    fun observeOptions(): Flow<Map<Long, LayerOptions>> =
        kotlinx.coroutines.flow.combine(observeAll(), optionsVersionFlow) { infos, _ -> infos }
            .map { infos -> infos.associate { it.id to options(it) } }
            .flowOn(io)

    /** Deletes the row and its payload file. */
    suspend fun delete(id: Long): Boolean = kotlinx.coroutines.withContext(io) {
        val file = dao.get(id)?.let(::fileOf)
        val removed = dao.delete(id) > 0
        if (removed) { file?.let { optionsFile(it).delete(); it.delete() } }
        removed
    }

    /**
     * Removes payload files no row references (a crash between copy and insert, a restore-validation
     * migration) once they are older than [minAgeMs], which protects imports in flight.
     */
    suspend fun deleteOrphanFiles(minAgeMs: Long = 60 * 60_000L, nowMs: Long = System.currentTimeMillis()): Int =
        kotlinx.coroutines.withContext(io) {
            val referenced = dao.referencedFiles().toSet()
            (layersDir.listFiles() ?: emptyArray()).count { f ->
                f.isFile && !f.name.endsWith(OPTIONS_SUFFIX) && f.name !in referenced && nowMs - f.lastModified() >= minAgeMs && f.delete()
            }
        }

    private companion object {
        const val OPTIONS_SUFFIX = ".opts"
        const val KEY_IMPORT_AREAS = "importAreas"
        const val KEY_SHOW_AREAS = "showAreas"
    }
}
