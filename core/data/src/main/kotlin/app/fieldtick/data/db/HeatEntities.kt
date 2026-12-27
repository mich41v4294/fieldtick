package app.fieldtick.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/*
 * Derived cache of the all-surveys heat map (schema v7). Everything here can be rebuilt from `samples`
 * (drop the rows, reset [HeatState]); it exists so a map with a million recorded samples answers a
 * viewport query from a few thousand pre-aggregated rows instead of scanning the samples table.
 * See [app.fieldtick.data.HeatHistoryRepository].
 */

/**
 * Sum / count / max of the dose rate of one session's GPS-tagged samples in one Web-Mercator cell
 * ([app.fieldtick.data.heat.HeatTiles]) at one stored level. Sums and counts (never means) so several
 * sessions combine exactly: `SUM(sumDose) / SUM(n)`.
 */
@Entity(
    tableName = "heat_cells",
    primaryKeys = ["sessionId", "z", "x", "y"],
    foreignKeys = [ForeignKey(Session::class, ["id"], ["sessionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["z", "x", "y"])],
)
data class HeatCellRow(
    val sessionId: Long,
    val z: Int,
    val x: Int,
    val y: Int,
    val n: Int,
    /** Sum of dose rates, µSv/h. */
    val sumDose: Double,
    /** Maximum dose rate, µSv/h. */
    val maxDose: Double,
)

/** Single row (`id = 1`): how far [HeatCellRow]s have caught up with `samples`. */
@Entity(tableName = "heat_state")
data class HeatState(
    @PrimaryKey val id: Int = 1,
    /** Every sample with `rowId <= lastRowId` is already counted. */
    val lastRowId: Long = 0,
    /** Aggregation rules version ([app.fieldtick.data.HeatHistoryRepository.ALGO_VERSION]); a mismatch rebuilds. */
    val algo: Int = 0,
)

/** One cell of a viewport query, merged over all matching sessions. */
data class HeatCellAgg(
    val x: Int,
    val y: Int,
    val n: Int,
    val sumDose: Double,
    val maxDose: Double,
)

/** The narrow sample projection the indexer streams. */
data class HeatSampleRow(
    val rowId: Long,
    val sessionId: Long,
    val lat: Double,
    val lon: Double,
    val dose: Double,
)

/** A detector seen in the recorded sessions (for the heat-map filter). */
data class HeatDetector(
    val deviceKey: String,
    val model: String,
    val serial: String,
    val sessions: Int,
)

@Dao
interface HeatDao {
    @Query("SELECT * FROM heat_state WHERE id = 1")
    suspend fun state(): HeatState?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setState(state: HeatState)

    @Query("DELETE FROM heat_cells")
    suspend fun clearCells()

    @Query("SELECT MAX(rowId) FROM samples")
    suspend fun maxSampleRowId(): Long?

    /** GPS-tagged, accurate-enough samples in `(after, upTo]` in insertion order. */
    @Query(
        """SELECT rowId, sessionId, lat, lon, doseRateMicroSvH AS dose FROM samples
           WHERE rowId > :after AND rowId <= :upTo AND lat IS NOT NULL AND lon IS NOT NULL
                 AND (accuracyM IS NULL OR accuracyM <= :maxAccuracyM)
           ORDER BY rowId LIMIT :limit""",
    )
    suspend fun samples(after: Long, upTo: Long, maxAccuracyM: Float, limit: Int): List<HeatSampleRow>

    @Query(
        """SELECT x, y, SUM(n) AS n, SUM(sumDose) AS sumDose, MAX(maxDose) AS maxDose FROM heat_cells
           WHERE z = :z AND x BETWEEN :x0 AND :x1 AND y BETWEEN :y0 AND :y1
           GROUP BY x, y LIMIT :limit""",
    )
    suspend fun cellsAll(z: Int, x0: Int, x1: Int, y0: Int, y1: Int, limit: Int): List<HeatCellAgg>

    /** Sessions overlapping `[fromMs, toMs]` (by their start and end), optionally of one detector. */
    @Query(
        """SELECT x, y, SUM(n) AS n, SUM(sumDose) AS sumDose, MAX(maxDose) AS maxDose FROM heat_cells
           WHERE z = :z AND x BETWEEN :x0 AND :x1 AND y BETWEEN :y0 AND :y1
             AND sessionId IN (SELECT id FROM sessions WHERE startWallMs <= :toMs
                               AND COALESCE(endWallMs, startWallMs) >= :fromMs
                               AND (:deviceKey IS NULL OR deviceKey = :deviceKey))
           GROUP BY x, y LIMIT :limit""",
    )
    suspend fun cellsFiltered(z: Int, x0: Int, x1: Int, y0: Int, y1: Int, fromMs: Long, toMs: Long, deviceKey: String?, limit: Int): List<HeatCellAgg>

    @Query(
        """SELECT x, y, SUM(n) AS n, SUM(sumDose) AS sumDose, MAX(maxDose) AS maxDose FROM heat_cells
           WHERE z = :z AND x BETWEEN :x0 AND :x1 AND y BETWEEN :y0 AND :y1 AND sessionId IN (:sessionIds)
           GROUP BY x, y LIMIT :limit""",
    )
    suspend fun cellsForSessions(z: Int, x0: Int, x1: Int, y0: Int, y1: Int, sessionIds: List<Long>, limit: Int): List<HeatCellAgg>

    @Query(
        """SELECT id FROM sessions WHERE startWallMs <= :toMs AND COALESCE(endWallMs, startWallMs) >= :fromMs
           AND (:deviceKey IS NULL OR deviceKey = :deviceKey)""",
    )
    suspend fun sessionIdsMatching(fromMs: Long, toMs: Long, deviceKey: String?): List<Long>

    @Query("SELECT COUNT(*) FROM heat_cells")
    suspend fun cellRowCount(): Int

    @Query(
        """SELECT deviceKey, MAX(deviceModel) AS model, MAX(deviceSerial) AS serial, COUNT(*) AS sessions
           FROM sessions GROUP BY deviceKey ORDER BY MAX(startWallMs) DESC""",
    )
    suspend fun detectors(): List<HeatDetector>
}
