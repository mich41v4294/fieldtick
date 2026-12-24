package app.fieldtick.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.Query
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow

/**
 * A persisted, format-neutral custom map layer. The original GPX bytes are kept so no extension or
 * metadata is lost when the layer is rendered again; [contentHash] is the import dedupe key.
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
    val xml: ByteArray,
    val createdAtWallMs: Long,
    val visible: Boolean = true,
)

@Dao
interface CustomMapLayerDao {
    @Insert suspend fun insert(row: CustomMapLayerRecord): Long

    @Query("SELECT * FROM custom_map_layers WHERE contentHash = :hash LIMIT 1")
    suspend fun findByHash(hash: String): CustomMapLayerRecord?

    @Query("SELECT * FROM custom_map_layers ORDER BY createdAtWallMs DESC, id DESC")
    fun observeAll(): Flow<List<CustomMapLayerRecord>>

    @Query("SELECT * FROM custom_map_layers ORDER BY createdAtWallMs DESC, id DESC")
    suspend fun all(): List<CustomMapLayerRecord>

    @Query("UPDATE custom_map_layers SET visible = :visible WHERE id = :id")
    suspend fun setVisible(id: Long, visible: Boolean): Int

    @Query("DELETE FROM custom_map_layers WHERE id = :id")
    suspend fun delete(id: Long): Int
}

/** Transactional persistence for user-created geographic layers, independent of detector sessions. */
class CustomMapLayerRepository internal constructor(
    private val db: FieldTickDatabase,
    private val io: kotlinx.coroutines.CoroutineDispatcher,
) {
    private val dao = db.customMapLayerDao()

    fun observeAll(): Flow<List<CustomMapLayerRecord>> = dao.observeAll()

    suspend fun all(): List<CustomMapLayerRecord> =
        kotlinx.coroutines.withContext(io) { dao.all() }

    suspend fun findByHash(hash: String): CustomMapLayerRecord? =
        kotlinx.coroutines.withContext(io) { dao.findByHash(hash) }

    /** Inserts once per content hash unless the user explicitly allows a duplicate layer. */
    suspend fun import(row: CustomMapLayerRecord, allowDuplicate: Boolean = false): Long = kotlinx.coroutines.withContext(io) {
        db.withTransaction {
            val existing = dao.findByHash(row.contentHash)
            if (existing != null && !allowDuplicate) existing.id else dao.insert(row.copy(id = 0))
        }
    }

    suspend fun setVisible(id: Long, visible: Boolean): Boolean = kotlinx.coroutines.withContext(io) {
        dao.setVisible(id, visible) > 0
    }

    suspend fun delete(id: Long): Boolean = kotlinx.coroutines.withContext(io) { dao.delete(id) > 0 }
}
