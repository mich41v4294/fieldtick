package app.fieldtick.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/*
 * Check-source log (schema v11): reference samples the user measures now and then to see whether a detector still
 * reads the same. See docs/measurement/CHECK_SOURCE.md and [app.fieldtick.data.CheckSourceRepository].
 */

/** A source the user checks detectors with ("Thoriated welding rod"). */
@Entity(tableName = "check_sources", indices = [Index(value = ["uuid"], unique = true)])
data class CheckSourceRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String = newUuid(),
    val name: String,
    /** Free text: where it is kept, how it is placed. */
    val note: String = "",
    /** Half-life in days to decay-correct the reference with; null = treat the source as constant. */
    val halfLifeDays: Double? = null,
    val createdAtWallMs: Long,
)

/**
 * One finished check run of one [CheckSourceRecord] on one detector. Detectors are keyed like the other detector
 * data (`deviceDriver` + `deviceKey`); `simulated` runs never mix with real history.
 */
@Entity(
    tableName = "check_runs",
    foreignKeys = [ForeignKey(CheckSourceRecord::class, ["id"], ["sourceId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["sourceId", "deviceKey", "wallMs"]), Index("wallMs"), Index(value = ["uuid"], unique = true)],
)
data class CheckRunRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String = newUuid(),
    val sourceId: Long,
    val deviceDriver: String,
    val deviceKey: String,
    val deviceModel: String,
    val simulated: Boolean = false,
    /** When the run finished (epoch ms). */
    val wallMs: Long,
    val sourceCps: Double,
    val sourceCpsSigma: Double,
    val sourceDurationMs: Long,
    val backgroundCps: Double,
    val backgroundCpsSigma: Double,
    val backgroundDurationMs: Long,
    /** When the background was counted; before [wallMs] when it was reused from an earlier run. */
    val backgroundWallMs: Long,
    val backgroundReused: Boolean = false,
    val netCps: Double,
    val netCpsSigma: Double,
    /** Net dose rate and its σ in µSv/h when the detector measures one. */
    val netDoseMicroSvH: Double? = null,
    val netDoseSigma: Double? = null,
    /** `CheckStopReason` name. */
    val stopReason: String,
    /** The target relative uncertainty (fraction) the run was started with. */
    val targetRelativeUncertainty: Double,
    val temperatureC: Double? = null,
    val batteryPct: Int? = null,
)

@Dao
interface CheckSourceDao {
    @Insert suspend fun insertSource(s: CheckSourceRecord): Long
    @Update suspend fun updateSource(s: CheckSourceRecord)
    @Query("DELETE FROM check_sources WHERE id = :id") suspend fun deleteSource(id: Long): Int
    @Query("SELECT * FROM check_sources WHERE id = :id") suspend fun getSource(id: Long): CheckSourceRecord?
    @Query("SELECT * FROM check_sources ORDER BY name COLLATE NOCASE, id") fun observeSources(): Flow<List<CheckSourceRecord>>
    @Query("SELECT * FROM check_sources ORDER BY name COLLATE NOCASE, id") suspend fun sources(): List<CheckSourceRecord>

    @Insert suspend fun insertRun(r: CheckRunRecord): Long
    @Query("DELETE FROM check_runs WHERE id = :id") suspend fun deleteRun(id: Long): Int
    @Query("SELECT * FROM check_runs WHERE id = :id") suspend fun getRun(id: Long): CheckRunRecord?
    @Query("SELECT * FROM check_runs WHERE sourceId = :sourceId ORDER BY wallMs, id") fun observeRunsOfSource(sourceId: Long): Flow<List<CheckRunRecord>>
    @Query("SELECT * FROM check_runs WHERE sourceId = :sourceId ORDER BY wallMs, id") suspend fun runsOfSource(sourceId: Long): List<CheckRunRecord>
    @Query("SELECT * FROM check_runs ORDER BY wallMs, id") suspend fun allRuns(): List<CheckRunRecord>
    @Query("SELECT * FROM check_runs ORDER BY wallMs, id") fun observeAllRuns(): Flow<List<CheckRunRecord>>
    @Query("SELECT MAX(wallMs) FROM check_runs") suspend fun newestRunWallMs(): Long?
    @Query("SELECT COUNT(*) FROM check_sources") suspend fun sourceCount(): Int

    /** The newest run of [sourceId] on one detector, whose background may be reused. */
    @Query(
        "SELECT * FROM check_runs WHERE sourceId = :sourceId AND deviceDriver = :driver AND deviceKey = :key " +
            "AND simulated = :simulated ORDER BY wallMs DESC, id DESC LIMIT 1",
    )
    suspend fun latestRun(sourceId: Long, driver: String, key: String, simulated: Boolean): CheckRunRecord?

    /** The newest background counted on one detector for any source (a background does not depend on the source). */
    @Query(
        "SELECT * FROM check_runs WHERE deviceDriver = :driver AND deviceKey = :key AND simulated = :simulated " +
            "ORDER BY backgroundWallMs DESC, id DESC LIMIT 1",
    )
    suspend fun latestBackgroundRun(driver: String, key: String, simulated: Boolean): CheckRunRecord?
}
