package app.fieldtick.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/*
 * Coverage and sweep (schema v12).
 *
 * `coverage_cells` is a derived cache like the heat map's: every row can be rebuilt from `samples` (drop the rows,
 * reset [CoverageState]). One row = one grid cell ([app.fieldtick.model.coverage.CoverageGrid], Web-Mercator z23, about
 * 3 m) that the detector's footprint swept in one session. `survey_areas` is user data: the areas of interest
 * (drawn on the map or picked from an imported GPX layer) and, for at most one of them, the running sweep helper.
 */

@Entity(
    tableName = "coverage_cells",
    primaryKeys = ["sessionId", "x", "y"],
    foreignKeys = [ForeignKey(Session::class, ["id"], ["sessionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["x", "y"])],
)
data class CoverageCellRow(
    val sessionId: Long,
    /** Web-Mercator tile x / y at z23. */
    val x: Int,
    val y: Int,
)

/** Single row (`id = 1`): how far [CoverageCellRow]s have caught up with `samples`. */
@Entity(tableName = "coverage_state")
data class CoverageState(
    @PrimaryKey val id: Int = 1,
    /** Every sample with `rowId <= lastRowId` is already marked. */
    val lastRowId: Long = 0,
    /** Marking rules version ([app.fieldtick.data.CoverageRepository.ALGO_VERSION]); a mismatch rebuilds. */
    val algo: Int = 0,
)

/**
 * An area of interest. [polygon] is the text form of `app.fieldtick.model.coverage.PolygonCodec`.
 * While [sweepActive] the sweep helper draws and tracks its lines; [sweepBearingDeg] is the resolved line direction
 * (stored, so every phone of a group regenerates the same lines) and [sweepSpacingM] the spacing.
 */
@Entity(tableName = "survey_areas")
data class SurveyArea(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val polygon: String,
    val createdWallMs: Long,
    /** Where the area came from: empty for one drawn on the map, else the imported layer's name. */
    val sourceLabel: String = "",
    @ColumnInfo(defaultValue = "0") val sweepActive: Boolean = false,
    val sweepSpacingM: Double? = null,
    val sweepBearingDeg: Double? = null,
    /** Position the first line should start near, chosen when the sweep was started (null = default order). */
    val sweepStartLat: Double? = null,
    val sweepStartLon: Double? = null,
    /** When the sweep was started (epoch ms): only surveys recorded since then count towards its lines. */
    val sweepStartedWallMs: Long? = null,
    /** Id of the group outing's shared plan this area's sweep belongs to (null = a sweep of my own). */
    val groupPlanId: String? = null,
    /** How the area was made: [AreaKind] name (DRAWN, WALKED, CIRCLE, IMPORTED). */
    @ColumnInfo(defaultValue = "'DRAWN'") val kind: String = AreaKind.DRAWN.name,
    /** Centre and radius of a circle area, so the radius can be edited later. */
    val circleLat: Double? = null,
    val circleLon: Double? = null,
    val circleRadiusM: Double? = null,
    /** When a sweep of this area was last started (epoch ms), for "last swept" in the list. */
    val lastSweptWallMs: Long? = null,
    /** Altitudes recorded while walking the boundary (`ElevationSamplesCodec` text); the planner's "from your walks" data. */
    val elevationSamples: String? = null,
    /** The running sweep's generated lines (the planner's plan codec text), so a restart keeps exactly the lines that were started. */
    val sweepPlan: String? = null,
    /** Who proposed the running group plan (member id hex) and the label shown for it; null for a sweep of my own. */
    val groupProposerHex: String? = null,
)

/**
 * Rows read through Android's 2 MB cursor window: an area whose polygon (or running sweep plan) text is longer than this is
 * skipped / blanked by the list queries instead of throwing `SQLiteBlobTooBigException`. Normal areas (at most 5 000 vertices,
 * about 110 000 characters) are far below it.
 */
const val AREA_MAX_READ_CHARS = 1_000_000

/** Every [SurveyArea] column; the sweep plan of an oversized row reads as null (the lines are regenerated). */
private const val AREA_COLUMNS =
    "id, name, polygon, createdWallMs, sourceLabel, sweepActive, sweepSpacingM, sweepBearingDeg, sweepStartLat, sweepStartLon, " +
        "sweepStartedWallMs, groupPlanId, kind, circleLat, circleLon, circleRadiusM, lastSweptWallMs, elevationSamples, " +
        "CASE WHEN length(sweepPlan) > $AREA_MAX_READ_CHARS THEN NULL ELSE sweepPlan END AS sweepPlan, groupProposerHex"

/** Where an area came from. */
enum class AreaKind { DRAWN, WALKED, CIRCLE, IMPORTED;

    companion object {
        fun of(name: String?): AreaKind = entries.firstOrNull { it.name == name } ?: DRAWN
    }
}

/**
 * Cells other group members covered, as learned from the outing's events (`CoverageSource`), kept after the outing so the
 * coverage layer and the area percent still include them. Grow-only and idempotent: the primary key makes a re-delivered or
 * late-synced cell a no-op. Derived data (the group store holds the originals).
 */
@Entity(tableName = "coverage_remote_cells", primaryKeys = ["memberHex", "x", "y"], indices = [Index(value = ["x", "y"])])
data class CoverageRemoteRow(val memberHex: String, val x: Int, val y: Int)

data class CoverageRemoteXY(val memberHex: String, val x: Int, val y: Int)

data class CoverageXY(val x: Int, val y: Int)

/** The narrow sample projection the marker streams. */
data class CoverageSampleRow(
    val rowId: Long,
    val sessionId: Long,
    val wallMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float?,
)

@Dao
interface CoverageDao {
    @Query("SELECT * FROM coverage_state WHERE id = 1")
    suspend fun state(): CoverageState?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setState(state: CoverageState)

    @Query("DELETE FROM coverage_cells")
    suspend fun clearCells()

    @Query("SELECT MAX(rowId) FROM samples")
    suspend fun maxSampleRowId(): Long?

    /** Finds made since [sinceMs] (the end-of-sweep summary). */
    @Query("SELECT COUNT(*) FROM finds WHERE wallMs >= :sinceMs")
    suspend fun findCountSince(sinceMs: Long): Int

    /** Highest dose rate of a GPS-tagged sample since [sinceMs] (µSv/h), null when there is none. */
    @Query("SELECT MAX(doseRateMicroSvH) FROM samples WHERE wallMs >= :sinceMs AND lat IS NOT NULL AND lon IS NOT NULL")
    suspend fun peakDoseSince(sinceMs: Long): Double?

    /** GPS-tagged samples in `(after, upTo]` in insertion order. Accuracy filtering is the marker's job. */
    @Query(
        """SELECT rowId, sessionId, wallMs, lat, lon, accuracyM FROM samples
           WHERE rowId > :after AND rowId <= :upTo AND lat IS NOT NULL AND lon IS NOT NULL
           ORDER BY rowId LIMIT :limit""",
    )
    suspend fun samples(after: Long, upTo: Long, limit: Int): List<CoverageSampleRow>

    /** The last [limit] GPS samples of a session up to [upTo], newest first (history for the marker's speed). */
    @Query(
        """SELECT rowId, sessionId, wallMs, lat, lon, accuracyM FROM samples
           WHERE sessionId = :sessionId AND rowId <= :upTo AND lat IS NOT NULL AND lon IS NOT NULL
           ORDER BY rowId DESC LIMIT :limit""",
    )
    suspend fun recentSamples(sessionId: Long, upTo: Long, limit: Int): List<CoverageSampleRow>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCells(rows: List<CoverageCellRow>)

    @Query(
        """SELECT x, y FROM coverage_cells WHERE x BETWEEN :x0 AND :x1 AND y BETWEEN :y0 AND :y1
           GROUP BY x, y LIMIT :limit""",
    )
    suspend fun cellsAll(x0: Int, x1: Int, y0: Int, y1: Int, limit: Int): List<CoverageXY>

    @Query(
        """SELECT x, y FROM coverage_cells WHERE x BETWEEN :x0 AND :x1 AND y BETWEEN :y0 AND :y1
           AND sessionId IN (:sessionIds) GROUP BY x, y LIMIT :limit""",
    )
    suspend fun cellsForSessions(x0: Int, x1: Int, y0: Int, y1: Int, sessionIds: List<Long>, limit: Int): List<CoverageXY>

    @Query("SELECT x, y FROM coverage_cells WHERE sessionId = :sessionId")
    suspend fun cellsOfSession(sessionId: Long): List<CoverageXY>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRemote(rows: List<CoverageRemoteRow>)

    @Query("SELECT memberHex, x, y FROM coverage_remote_cells WHERE x BETWEEN :x0 AND :x1 AND y BETWEEN :y0 AND :y1 LIMIT :limit")
    suspend fun remoteIn(x0: Int, x1: Int, y0: Int, y1: Int, limit: Int): List<CoverageRemoteXY>

    @Query("SELECT COUNT(*) FROM coverage_remote_cells")
    suspend fun remoteCount(): Int

    @Query("SELECT COUNT(*) FROM coverage_cells")
    suspend fun cellRowCount(): Int

    @Query("SELECT COUNT(*) FROM coverage_cells WHERE sessionId = :sessionId")
    suspend fun cellCount(sessionId: Long): Int

    // ---- Areas of interest / sweep
    @Query("SELECT $AREA_COLUMNS FROM survey_areas WHERE length(polygon) <= $AREA_MAX_READ_CHARS ORDER BY createdWallMs DESC, id DESC")
    fun observeAreas(): Flow<List<SurveyArea>>

    @Query("SELECT $AREA_COLUMNS FROM survey_areas WHERE length(polygon) <= $AREA_MAX_READ_CHARS ORDER BY createdWallMs DESC, id DESC")
    suspend fun areas(): List<SurveyArea>

    @Query("SELECT $AREA_COLUMNS FROM survey_areas WHERE id = :id AND length(polygon) <= $AREA_MAX_READ_CHARS")
    suspend fun area(id: Long): SurveyArea?

    /** Areas too big to read through the cursor window (saved by older versions); see `CoverageRepository.repairOversizedAreas`. */
    @Query("SELECT id FROM survey_areas WHERE length(polygon) > $AREA_MAX_READ_CHARS")
    suspend fun oversizedAreaIds(): List<Long>

    @Query("SELECT length(polygon) FROM survey_areas WHERE id = :id")
    suspend fun polygonLength(id: Long): Int

    @Query("SELECT substr(polygon, :from, :count) FROM survey_areas WHERE id = :id")
    suspend fun polygonChunk(id: Long, from: Int, count: Int): String

    @Query("UPDATE survey_areas SET polygon = :polygon WHERE id = :id")
    suspend fun setPolygonText(id: Long, polygon: String)

    @Insert
    suspend fun insertArea(area: SurveyArea): Long

    @Query("UPDATE survey_areas SET sweepPlan = :text WHERE id = :id")
    suspend fun setSweepPlan(id: Long, text: String?)

    @Query("UPDATE survey_areas SET name = :name WHERE id = :id")
    suspend fun renameArea(id: Long, name: String)

    /** New shape of an area; a circle keeps its centre and radius, anything else clears them. */
    @Query("UPDATE survey_areas SET polygon = :polygon, kind = :kind, circleLat = :circleLat, circleLon = :circleLon, circleRadiusM = :circleRadiusM WHERE id = :id")
    suspend fun updateShape(id: Long, polygon: String, kind: String, circleLat: Double?, circleLon: Double?, circleRadiusM: Double?)

    @Query("DELETE FROM survey_areas WHERE id = :id")
    suspend fun deleteArea(id: Long)

    @Query("UPDATE survey_areas SET sweepActive = 0, sweepSpacingM = NULL, sweepBearingDeg = NULL, sweepStartLat = NULL, sweepStartLon = NULL, sweepStartedWallMs = NULL, groupProposerHex = NULL, sweepPlan = NULL WHERE sweepActive = 1")
    suspend fun stopAllSweeps()

    /** Unlinks areas adopted from plans of these proposers (a deleted group's members): the area stays, the group link goes. */
    @Query("UPDATE survey_areas SET sweepActive = 0, sweepSpacingM = NULL, sweepBearingDeg = NULL, sweepStartLat = NULL, sweepStartLon = NULL, sweepStartedWallMs = NULL, groupPlanId = NULL, groupProposerHex = NULL, sweepPlan = NULL WHERE groupProposerHex IN (:proposers)")
    suspend fun unlinkGroupProposers(proposers: List<String>): Int

    @Query("UPDATE survey_areas SET sweepActive = 1, sweepSpacingM = :spacingM, sweepBearingDeg = :bearingDeg, sweepStartLat = :startLat, sweepStartLon = :startLon, sweepStartedWallMs = :startedMs, groupPlanId = :groupPlanId, groupProposerHex = :proposerHex, lastSweptWallMs = :lastSweptMs WHERE id = :id")
    suspend fun startSweep(id: Long, spacingM: Double, bearingDeg: Double, startLat: Double?, startLon: Double?, startedMs: Long, groupPlanId: String?, proposerHex: String?, lastSweptMs: Long)

    /** Sessions that were recording at or after [sinceMs] (started later, or still/last running then). */
    @Query("SELECT id FROM sessions WHERE COALESCE(endWallMs, 9223372036854775807) >= :sinceMs")
    suspend fun sessionIdsSince(sinceMs: Long): List<Long>
}
