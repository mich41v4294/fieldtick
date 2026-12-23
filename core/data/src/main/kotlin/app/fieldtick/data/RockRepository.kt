package app.fieldtick.data

import androidx.room.withTransaction
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.RockMeasurement
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** Rankings for rock measurements. */
enum class RockSort { SCORE, CONTACT_DOSE, RATIO, NEWEST }

/** Rock measurements (stationary, background-subtracted) and their ranking. */
class RockRepository internal constructor(
    private val db: FieldTickDatabase,
    private val io: CoroutineDispatcher,
) {
    private val dao = db.rockDao()

    /**
     * Saves a measurement. If [RockMeasurement.findId] is set and [linkToFind] is true, the find's
     * `rockMeasurementId` is pointed at it (latest measurement wins) in the same transaction.
     */
    suspend fun save(m: RockMeasurement, linkToFind: Boolean = true): Long = withContext(io) {
        db.withTransaction {
            val id = dao.insert(m.copy(id = 0))
            if (linkToFind && m.findId != null) db.findDao().linkRock(m.findId, id)
            id
        }
    }

    /** Attaches an existing measurement to a find (and makes it the find's primary measurement). */
    suspend fun attachToFind(rockId: Long, findId: Long) = withContext(io) {
        db.withTransaction {
            val m = dao.get(rockId) ?: return@withTransaction
            dao.update(m.copy(findId = findId))
            db.findDao().linkRock(findId, rockId)
        }
    }

    suspend fun get(id: Long): RockMeasurement? = withContext(io) { dao.get(id) }

    /** Updates a stored measurement (e.g. protocol metadata once its spectrum is saved). Keeps the find link. */
    suspend fun update(m: RockMeasurement) = withContext(io) { dao.update(m) }

    /**
     * 1-based rank of [id] by score (known background first, like the leaderboard) and the number ranked, among
     * all measurements or — [onlyCompliant] — standard-protocol ones of the same [geometry] (specimens and outcrops
     * are never ranked together); null when [id] is not among them.
     */
    suspend fun rank(id: Long, onlyCompliant: Boolean, geometry: String? = null): Pair<Int, Int>? = withContext(io) {
        val all = dao.rankingSnapshot(onlyCompliant, geometry)
        val i = all.indexOfFirst { it.id == id }
        if (i < 0) null else (i + 1) to all.size
    }

    fun observeRanking(sort: RockSort = RockSort.SCORE, onlySettled: Boolean = false): Flow<List<RockMeasurement>> = when (sort) {
        RockSort.SCORE -> dao.observeByScore(onlySettled)
        RockSort.CONTACT_DOSE -> dao.observeByContactDose(onlySettled)
        RockSort.RATIO -> dao.observeByRatio(onlySettled)
        RockSort.NEWEST -> dao.observeNewest(onlySettled)
    }

    fun observeForFind(findId: Long): Flow<List<RockMeasurement>> = dao.observeForFind(findId)

    /** Deletes a measurement and clears any find link to it. */
    suspend fun delete(id: Long): Boolean = withContext(io) {
        db.withTransaction {
            db.findDao().unlinkRock(id)
            dao.delete(id) > 0
        }
    }
}
